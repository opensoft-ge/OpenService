package ge.opensoft.openservice;

import static ge.opensoft.openservice.EmployeeCasesAcceptance.result;
import static ge.opensoft.openservice.ServiceStatusAcceptance.at;
import static ge.opensoft.openservice.Values.*;
import static ge.opensoft.openservice.WorkflowSupport.*;
import static org.junit.jupiter.api.Assertions.*;

import java.util.*;

/** An agent records an outage from an incident, links the problem and change to it, and each record shows the other. */
final class TaskOutagesAcceptance {
    private static final String AGENT = "TaskOutageAgent", FAN = "TaskOutageFan", READER = "TaskOutageReader";
    private final WorkflowSupport h;

    private TaskOutagesAcceptance(WorkflowSupport h) {
        this.h = h;
    }

    static void run(WorkflowSupport h) throws Exception {
        new TaskOutagesAcceptance(h).journey();
    }

    static String api(String table, String id) {
        return "/api/openservice/task-outages/" + table + "/" + id;
    }

    private Map<String, Object> page(String table, String id, String user) throws Exception {
        return result(h.get(api(table, id), auth(user)));
    }

    private java.net.http.HttpResponse<byte[]> post(String table, String id, Map<String, Object> body, String user) throws Exception {
        return h.json("POST", api(table, id), body, auth(user));
    }

    static Map<String, Object> create(String ci, long begin, String summary) {
        return map("operation", "create", "ci", ci, "request_id", id(), "kind", "outage", "begin", at(begin), "end", "", "summary", summary,
                "evidence", "Payslip downloads fail for every employee");
    }

    private List<String> notices(String user, String prefix) throws Exception {
        var messages = new ArrayList<String>();
        for (var notice : SlaAlertsAcceptance.notices(h, user))
            if (notice.get("message").toString().startsWith(prefix)) messages.add(notice.get("message").toString());
        return messages;
    }

    private static List<Object> outages(Map<String, Object> page) {
        return objects(page.get("outages")).stream().map(row -> row.get("outage_id")).toList();
    }

    private Map<String, Object> ciEntry(String ci, String outage) throws Exception {
        return ServiceOutagesAcceptance.entry(result(h.get(ServiceOutagesAcceptance.api(ci), auth(AGENT))), outage);
    }

    private static int events(WorkflowSupport h, String record, String action) throws Exception {
        try (var db = h.store.open()) {
            return (int) db.count("SELECT COUNT(*) FROM os_event WHERE record_id=? AND action=?", record, action);
        }
    }

    private void journey() throws Exception {
        for (var account : List.of(List.of(AGENT, "agent"), List.of(FAN, "requester"), List.of(READER, "reader")))
            h.account(account.get(0), account.get(1));
        String label = "Payroll portal " + id().substring(0, 8);
        String ci = TypedRelationshipsAcceptance.record(h, "cmdb_ci", label), service = "Payroll " + id().substring(0, 6);
        ServiceStatusAcceptance.publish(h, ci, 0, service, false, true);
        result(h.json("POST", "/api/openservice/service-status/" + ci, map("following", true), auth(FAN)));
        String incident = TypedRelationshipsAcceptance.record(h, "incident", "Payslips will not open"),
                problem = TypedRelationshipsAcceptance.record(h, "problem", "Payroll portal certificate expired"),
                change = TypedRelationshipsAcceptance.record(h, "change_request", "Renew the payroll certificate");
        try {
            journey(ci, label, service, incident, problem, change);
        } finally {
            // The store is shared across journeys, some of which expect an empty status board.
            ServiceStatusAcceptance.publish(h, ci, 1, service, false, false);
        }
    }

    private void journey(String ci, String label, String service, String incident, String problem, String change) throws Exception {
        long now = System.currentTimeMillis();

        // Only desk staff use the outage page of a record.
        assertEquals(403, h.get(api("incident", incident), auth(FAN)).statusCode());
        assertEquals(403, h.get(api("incident", incident), auth(READER)).statusCode());
        assertEquals(403, post("incident", incident, create(ci, now - 300_000, "Payslips fail"), FAN).statusCode());
        assertEquals(404, h.get(api("incident", id()), auth(AGENT)).statusCode());
        assertEquals(404, h.get(api("sc_request", incident), auth(AGENT)).statusCode());
        assertEquals(400, h.get(api("incident", incident) + "?sort=begin", auth(AGENT)).statusCode());
        var empty = result(h.get(api("incident", incident) + "?q=" + java.net.URLEncoder.encode(label, "UTF-8"), auth(AGENT)));
        assertEquals(List.of(), empty.get("outages"));
        assertEquals(true, empty.get("can_edit"));
        assertEquals(List.of(ci), objects(empty.get("items")).stream().map(row -> row.get("value")).toList());

        // The agent records the outage from the incident: it lands on the item, its status page and its followers.
        assertEquals(400, post("incident", incident, map("operation", "replace"), AGENT).statusCode());
        var extra = create(ci, now - 300_000, "Payslips fail");
        extra.put("record_revision", 0);
        assertEquals(400, post("incident", incident, extra, AGENT).statusCode());
        var planned = create(ci, now + 300_000, "Planned without end");
        planned.put("kind", "planned");
        assertEquals(400, post("incident", incident, planned, AGENT).statusCode());
        assertEquals(404, post("incident", incident, create(id(), now - 300_000, "Unknown item"), AGENT).statusCode());
        var body = create(ci, now - 300_000, "Payslips fail");
        var recorded = result(post("incident", incident, body, AGENT));
        var linked = objects(recorded.get("outages")).getFirst();
        String outage = linked.get("outage_id").toString();
        assertEquals(List.of(ci, label, "outage", "ongoing", true, "Payslips fail"),
                List.of(linked.get("record_id"), linked.get("ci"), linked.get("kind"), linked.get("status"), linked.get("origin"), linked.get("summary")));
        assertEquals(List.of(service + ": Outage since " + at(now - 300_000) + "."), notices(FAN, service));
        // Submitting the same reviewed request again changes nothing.
        assertEquals(List.of(outage), outages(result(post("incident", incident, body, AGENT))));
        assertEquals(1, notices(FAN, service).size());
        assertEquals(1, events(h, incident, "outage.recorded"));
        assertEquals("outage", result(h.get("/api/openservice/service-status/" + ci, auth(FAN))).get("status"));

        // The problem and the change link to the same outage; linking twice changes nothing.
        var problemPage = page("problem", problem, AGENT);
        assertTrue(objects(problemPage.get("open")).stream().anyMatch(row -> row.get("outage_id").equals(outage)));
        assertEquals(List.of(outage), outages(result(post("problem", problem, map("operation", "link", "outage_id", outage), AGENT))));
        assertEquals(false, objects(page("problem", problem, AGENT).get("outages")).getFirst().get("origin"));
        assertFalse(objects(page("problem", problem, AGENT).get("open")).stream().anyMatch(row -> row.get("outage_id").equals(outage)));
        result(post("problem", problem, map("operation", "link", "outage_id", outage), AGENT));
        assertEquals(1, events(h, problem, "outage.linked"));
        result(post("change_request", change, map("operation", "link", "outage_id", outage), "admin"));
        var tasks = object(ciEntry(ci, outage).get("tasks"));
        assertEquals(List.of(incident, problem, change), objects(tasks.get("visible")).stream().map(row -> row.get("sys_id")).toList());
        assertEquals(List.of(true, false, false), objects(tasks.get("visible")).stream().map(row -> row.get("origin")).toList());
        assertTrue(objects(tasks.get("visible")).getFirst().get("number").toString().startsWith("INC"));
        var ciPage = html(h.get("/record/cmdb_ci/" + ci + "/outages", auth(AGENT)));
        assertTrue(ciPage.contains("Linked records:"), ciPage);
        assertTrue(ciPage.contains("(recorded from it)"));
        var taskPage = html(h.get("/record/incident/" + incident + "/outages", auth(AGENT)));
        assertTrue(taskPage.contains(label + ": Payslips fail"), taskPage);
        assertTrue(taskPage.contains("recorded from this record"));
        assertTrue(html(h.get("/record/incident/" + incident, auth(AGENT))).contains("/record/incident/" + incident + "/outages"));

        // Records an agent cannot open are counted, not named.
        Map<String, Object> original;
        try (var db = h.store.open()) {
            original = Service.schema(db, "change_request");
        }
        var restricted = new LinkedHashMap<>(original);
        restricted.put("record_roles", map("read", List.of("admin")));
        ReferencePickerAcceptance.writeSchema(h, "change_request", restricted);
        try {
            var hidden = object(ciEntry(ci, outage).get("tasks"));
            assertEquals(2, objects(hidden.get("visible")).size());
            assertEquals(1, ((Number) hidden.get("hidden")).intValue());
            assertTrue(html(h.get("/record/cmdb_ci/" + ci + "/outages", auth(AGENT))).contains("and 1 you cannot open"));
        } finally {
            ReferencePickerAcceptance.writeSchema(h, "change_request", original);
        }

        // Outages on items the agent cannot read are counted, never described, and cannot be linked.
        try (var db = h.store.open()) {
            original = Service.schema(db, "cmdb_ci");
        }
        String fresh = TypedRelationshipsAcceptance.record(h, "incident", "Payroll looks slow");
        assertTrue(objects(page("incident", fresh, AGENT).get("open")).stream().anyMatch(row -> row.get("outage_id").equals(outage)));
        var hiddenItems = new LinkedHashMap<>(original);
        hiddenItems.put("record_roles", map("read", List.of("admin")));
        ReferencePickerAcceptance.writeSchema(h, "cmdb_ci", hiddenItems);
        try {
            var blind = page("incident", incident, AGENT);
            assertEquals(List.of(), blind.get("outages"));
            assertEquals(1, ((Number) blind.get("hidden_outages")).intValue());
            assertEquals(List.of(), blind.get("open"));
            assertFalse(objects(page("incident", fresh, AGENT).get("open")).stream().anyMatch(row -> row.get("outage_id").equals(outage)));
            assertEquals(List.of(), blind.get("items"));
            assertTrue(html(h.get("/record/incident/" + incident + "/outages", auth(AGENT))).contains("1 linked outage is on items you cannot open."));
            assertEquals(403, post("change_request", change, map("operation", "link", "outage_id", outage), AGENT).statusCode());
            assertEquals(1, ((Number) page("problem", problem, AGENT).get("hidden_outages")).intValue());
        } finally {
            ReferencePickerAcceptance.writeSchema(h, "cmdb_ci", original);
        }
        assertEquals(0, ((Number) page("incident", incident, AGENT).get("hidden_outages")).intValue());

        // Without update rights on the record, the agent can read the links but not change them.
        try (var db = h.store.open()) {
            original = Service.schema(db, "problem");
        }
        var readOnly = new LinkedHashMap<>(original);
        readOnly.put("record_roles", map("update", List.of("admin")));
        ReferencePickerAcceptance.writeSchema(h, "problem", readOnly);
        try {
            assertEquals(false, page("problem", problem, AGENT).get("can_edit"));
            assertEquals(403, post("problem", problem, map("operation", "unlink", "outage_id", outage), AGENT).statusCode());
            assertFalse(html(h.get("/record/problem/" + problem + "/outages", auth(AGENT))).contains("Record an outage from this record"));
        } finally {
            ReferencePickerAcceptance.writeSchema(h, "problem", original);
        }

        // Unlinking removes only the link; unknown and cancelled outages are refused.
        assertEquals(List.of(), outages(result(post("change_request", change, map("operation", "unlink", "outage_id", outage), AGENT))));
        assertEquals(404, post("change_request", change, map("operation", "unlink", "outage_id", outage), AGENT).statusCode());
        assertEquals(1, events(h, change, "outage.unlinked"));
        assertEquals(404, post("change_request", change, map("operation", "link", "outage_id", id()), AGENT).statusCode());
        assertEquals(400, post("change_request", change, map("operation", "link", "outage_id", outage, "note", "x"), AGENT).statusCode());
        String withdrawn = ServiceOutagesAcceptance.create(h, ci, "degradation", at(now - 120_000), "").get("outage_id").toString();
        result(h.json("POST", ServiceOutagesAcceptance.api(ci), ServiceOutagesAcceptance.command(h, ci, withdrawn, "cancel"), auth("admin")));
        assertEquals(409, post("change_request", change, map("operation", "link", "outage_id", withdrawn), AGENT).statusCode());

        // Recovery is recorded on the item and every linked record shows it.
        ServiceOutagesAcceptance.close(h, ci, outage, at(now - 60_000));
        assertEquals("ended", objects(page("problem", problem, AGENT).get("outages")).getFirst().get("status"));
        assertTrue(notices(FAN, service).contains(service + ": Outage ended at " + at(now - 60_000) + "."));
        assertFalse(objects(page("change_request", change, AGENT).get("open")).stream().anyMatch(row -> row.get("outage_id").equals(outage)));

        // Deleting a record removes its links but keeps the outage evidence.
        assertEquals(204, h.json("DELETE", "/api/now/table/incident/" + incident, map(), auth("admin")).statusCode());
        assertEquals(List.of(problem), objects(object(ciEntry(ci, outage).get("tasks")).get("visible")).stream().map(row -> row.get("sys_id")).toList());
    }

    /** A record links at most 50 outages, and an outage at most 200 records. */
    static void capacity(WorkflowSupport h) throws Exception {
        h.account(AGENT, "agent");
        String ci = TypedRelationshipsAcceptance.record(h, "cmdb_ci", "Crowded item"), busy = TypedRelationshipsAcceptance.record(h, "incident", "Busy incident"),
                spare = TypedRelationshipsAcceptance.record(h, "incident", "Spare incident");
        long now = System.currentTimeMillis();
        String last = null, shared;
        try (var db = h.store.open()) {
            PlatformFoundationTest.bind(db);
            for (int n = 0; n < 51; n++) {
                last = ServiceOutages.save(db, ci, ServiceOutagesAcceptance.body("outage", at(now - 1_000_000 + n * 1000L), at(now - 1_000_000 + n * 1000L + 500)), now).get("outage_id").toString();
                if (n < 50) db.update("INSERT INTO os_task_outage(outage_id,task_id,task_table,origin,created_at) VALUES(?,?,?,0,?)", last, busy, "incident", now);
            }
            shared = ServiceOutages.save(db, ci, ServiceOutagesAcceptance.body("outage", at(now - 10_000), ""), now).get("outage_id").toString();
            for (int n = 0; n < 200; n++) {
                String task = Service.create(db, "incident", map("short_description", "Linked " + n), "admin").get("sys_id").toString();
                db.update("INSERT INTO os_task_outage(outage_id,task_id,task_table,origin,created_at) VALUES(?,?,?,0,?)", shared, task, "incident", now);
            }
            db.connection.commit();
        }
        var full = h.json("POST", api("incident", busy), map("operation", "link", "outage_id", last), auth(AGENT));
        assertEquals(400, full.statusCode());
        assertTrue(html(full).contains("A record can link at most 50 outages"));
        var crowded = h.json("POST", api("incident", spare), map("operation", "link", "outage_id", shared), auth(AGENT));
        assertEquals(400, crowded.statusCode());
        assertTrue(html(crowded).contains("An outage can link at most 200 records"));
        // The cap applies to new links only: an existing link can be repeated.
        try (var db = h.store.open()) {
            last = db.one("SELECT outage_id FROM os_task_outage WHERE task_id=? ORDER BY outage_id LIMIT 1", busy).get("outage_id").toString();
        }
        assertEquals(200, h.json("POST", api("incident", busy), map("operation", "link", "outage_id", last), auth(AGENT)).statusCode());
    }
}
