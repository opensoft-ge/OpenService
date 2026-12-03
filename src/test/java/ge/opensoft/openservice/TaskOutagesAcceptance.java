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

    // QA round proofs: each creates its own data and restores what it changes.

    private static Map<String, Object> restrict(WorkflowSupport h, String table, String key, Object value) throws Exception {
        Map<String, Object> original;
        try (var db = h.store.open()) {
            original = Service.schema(db, table);
        }
        var changed = new LinkedHashMap<>(original);
        changed.put(key, value);
        ReferencePickerAcceptance.writeSchema(h, table, changed);
        return original;
    }

    private static void cancelAll(WorkflowSupport h, String ci) throws Exception {
        try (var db = h.store.open()) {
            db.update("UPDATE os_ci_outage SET cancelled=1 WHERE record_id=?", ci);
            db.connection.commit();
        }
    }

    private static String linkNew(WorkflowSupport h, String table, String task, String ci, String summary) throws Exception {
        return objects(result(h.json("POST", api(table, task), create(ci, System.currentTimeMillis() - 300_000, summary), auth("admin"))).get("outages"))
                .getFirst().get("outage_id").toString();
    }

    /** F1: a configuration item label hidden by a field rule never reaches the agent. */
    static void qaHiddenCiLabel(WorkflowSupport h) throws Exception {
        h.account(AGENT, "agent");
        String label = "Hidden label " + id().substring(0, 8);
        String ci = TypedRelationshipsAcceptance.record(h, "cmdb_ci", label),
                incident = TypedRelationshipsAcceptance.record(h, "incident", "Label check"),
                fresh = TypedRelationshipsAcceptance.record(h, "incident", "Label check fresh");
        linkNew(h, "incident", incident, ci, "Label outage summary");
        var original = restrict(h, "cmdb_ci", "field_rules", map("short_description", map("type", "string", "read_roles", List.of("admin"))));
        try {
            var linked = result(h.get(api("incident", incident), auth(AGENT)));
            assertEquals("Label outage summary", objects(linked.get("outages")).getFirst().get("summary"));
            assertFalse(JSON.writeValueAsString(linked.get("outages")).contains(label), "outages[].ci leaks the hidden label");
            var open = result(h.get(api("incident", fresh), auth(AGENT)));
            assertFalse(JSON.writeValueAsString(open.get("open")).contains(label), "open[].ci leaks the hidden label");
            var page = html(h.get("/record/incident/" + incident + "/outages", auth(AGENT)));
            assertTrue(page.contains("Label outage summary"), page);
            assertFalse(page.contains(label), "HTML leaks the hidden label");
            assertFalse(page.contains("null"), "HTML prints null for the hidden label");
        } finally {
            ReferencePickerAcceptance.writeSchema(h, "cmdb_ci", original);
            cancelAll(h, ci);
        }
    }

    /** F2: an incident summary hidden by a field rule never reaches the agent through the item's outage history. */
    static void qaHiddenTaskSummary(WorkflowSupport h) throws Exception {
        h.account(AGENT, "agent");
        String summary = "Secret incident " + id().substring(0, 8);
        String ci = TypedRelationshipsAcceptance.record(h, "cmdb_ci", "Summary check item"),
                incident = TypedRelationshipsAcceptance.record(h, "incident", summary);
        String outage = linkNew(h, "incident", incident, ci, "Summary check outage");
        var original = restrict(h, "incident", "field_rules", map("short_description", map("type", "string", "read_roles", List.of("admin"))));
        try {
            var tasks = object(ServiceOutagesAcceptance.entry(result(h.get(ServiceOutagesAcceptance.api(ci), auth(AGENT))), outage).get("tasks"));
            var visible = objects(tasks.get("visible")).getFirst();
            assertEquals(List.of("incident", incident, true), List.of(visible.get("table"), visible.get("sys_id"), visible.get("origin")));
            assertTrue(visible.get("number").toString().startsWith("INC"));
            assertFalse(JSON.writeValueAsString(tasks).contains(summary), "tasks.visible[] leaks the hidden incident summary");
        } finally {
            ReferencePickerAcceptance.writeSchema(h, "incident", original);
            cancelAll(h, ci);
        }
    }

    /** F3: the item search refuses queries longer than 200 characters. */
    static void qaLongQuery(WorkflowSupport h) throws Exception {
        h.account(AGENT, "agent");
        String incident = TypedRelationshipsAcceptance.record(h, "incident", "Long query check");
        assertEquals(400, h.get(api("incident", incident) + "?q=" + "a".repeat(201), auth(AGENT)).statusCode());
    }

    /** F4: outages on items the viewer cannot read do not use up the linkable list. */
    static void qaOpenListCrowded(WorkflowSupport h) throws Exception {
        h.account(AGENT, "agent");
        String readable = TypedRelationshipsAcceptance.record(h, "cmdb_ci", "Readable crowded item"),
                hidden = TypedRelationshipsAcceptance.record(h, "cmdb_ci", "Private crowded item"),
                fresh = TypedRelationshipsAcceptance.record(h, "incident", "Crowded open list");
        long now = System.currentTimeMillis(), day = 86_400_000L, start = now + 200 * day;
        String visible, owner;
        try (var db = h.store.open()) {
            owner = RecordAccess.owner(db, "admin");
        }
        ProblemInvestigationsAcceptance.access(h, "cmdb_ci", hidden, "private", owner);
        try (var db = h.store.open()) {
            PlatformFoundationTest.bind(db);
            visible = ServiceOutages.save(db, readable, ServiceOutagesAcceptance.body("planned", at(start), at(start + 3_600_000)), now).get("outage_id").toString();
            for (int n = 0; n < 50; n++) {
                long begin = start + day + n * 3_600_000L;
                ServiceOutages.save(db, hidden, ServiceOutagesAcceptance.body("planned", at(begin), at(begin + 1_800_000)), now);
            }
            db.connection.commit();
        }
        try {
            var open = objects(result(h.get(api("incident", fresh), auth(AGENT))).get("open"));
            assertFalse(open.stream().anyMatch(row -> row.get("record_id").equals(hidden)));
            assertTrue(open.stream().anyMatch(row -> row.get("outage_id").equals(visible)), "the readable outage is missing from open");
        } finally {
            cancelAll(h, readable);
            cancelAll(h, hidden);
        }
    }

    /** F5: without update rights on configuration items, the record form is not offered. */
    static void qaCreateFormNeedsItemUpdate(WorkflowSupport h) throws Exception {
        h.account(AGENT, "agent");
        String ci = TypedRelationshipsAcceptance.record(h, "cmdb_ci", "Update check item"),
                incident = TypedRelationshipsAcceptance.record(h, "incident", "Update check");
        var original = restrict(h, "cmdb_ci", "record_roles", map("update", List.of("admin")));
        try {
            assertEquals(403, h.json("POST", api("incident", incident), create(ci, System.currentTimeMillis() - 300_000, "Refused"), auth(AGENT)).statusCode());
            var page = html(h.get("/record/incident/" + incident + "/outages", auth(AGENT)));
            assertTrue(page.contains("Link an outage already recorded"), page);
            assertFalse(page.contains("Record an outage from this record"), "the record form is offered to an agent who cannot update items");
        } finally {
            ReferencePickerAcceptance.writeSchema(h, "cmdb_ci", original);
            cancelAll(h, ci);
        }
    }

    /** F6: when every linked record is hidden, the item page does not begin the count with "and". */
    static void qaAllLinksHidden(WorkflowSupport h) throws Exception {
        h.account(AGENT, "agent");
        String ci = TypedRelationshipsAcceptance.record(h, "cmdb_ci", "All hidden item"),
                incident = TypedRelationshipsAcceptance.record(h, "incident", "All hidden incident"),
                problem = TypedRelationshipsAcceptance.record(h, "problem", "All hidden problem"),
                change = TypedRelationshipsAcceptance.record(h, "change_request", "All hidden change");
        String outage = linkNew(h, "incident", incident, ci, "All hidden outage");
        result(h.json("POST", api("problem", problem), map("operation", "link", "outage_id", outage), auth("admin")));
        result(h.json("POST", api("change_request", change), map("operation", "link", "outage_id", outage), auth("admin")));
        var originals = new LinkedHashMap<String, Map<String, Object>>();
        try {
            for (String table : List.of("incident", "problem", "change_request"))
                originals.put(table, restrict(h, table, "record_roles", map("read", List.of("admin"))));
            var text = html(h.get("/record/cmdb_ci/" + ci + "/outages", auth(AGENT))).replaceAll("<[^>]+>", "").replaceAll("\\s+", " ");
            assertTrue(text.contains("Linked records: 3 you cannot open."), () -> text.substring(text.indexOf("Linked records:"), text.indexOf("Linked records:") + 40));
        } finally {
            for (var original : originals.entrySet()) ReferencePickerAcceptance.writeSchema(h, original.getKey(), original.getValue());
            cancelAll(h, ci);
        }
    }

    /** F7: the JSON API refuses a csrf key like any other unknown field. */
    static void qaApiCsrfKey(WorkflowSupport h) throws Exception {
        h.account(AGENT, "agent");
        String ci = TypedRelationshipsAcceptance.record(h, "cmdb_ci", "Csrf check item"),
                incident = TypedRelationshipsAcceptance.record(h, "incident", "Csrf check");
        String outage = ServiceOutagesAcceptance.create(h, ci, "outage", at(System.currentTimeMillis() - 120_000), "").get("outage_id").toString();
        try {
            assertEquals(400, h.json("POST", api("incident", incident), map("operation", "link", "outage_id", outage, "csrf", "x"), auth(AGENT)).statusCode());
        } finally {
            cancelAll(h, ci);
        }
    }

    /** Round 2 F1: replaying a create after its outage was cancelled and unlinked does not link the cancelled outage again. */
    static void qaRound2ReplayCancelled(WorkflowSupport h) throws Exception {
        h.account(AGENT, "agent");
        String ci = TypedRelationshipsAcceptance.record(h, "cmdb_ci", "Replay check item"),
                incident = TypedRelationshipsAcceptance.record(h, "incident", "Replay check");
        var body = create(ci, System.currentTimeMillis() - 300_000, "Replay outage");
        try {
            String outage = objects(result(h.json("POST", api("incident", incident), body, auth(AGENT))).get("outages")).getFirst().get("outage_id").toString();
            result(h.json("POST", ServiceOutagesAcceptance.api(ci), ServiceOutagesAcceptance.command(h, ci, outage, "cancel"), auth("admin")));
            result(h.json("POST", api("incident", incident), map("operation", "unlink", "outage_id", outage), auth(AGENT)));
            var replay = h.json("POST", api("incident", incident), body, auth(AGENT));
            assertEquals(409, replay.statusCode(), () -> "replayed create: " + new String(replay.body()));
            try (var db = h.store.open()) {
                assertEquals(0, db.count("SELECT COUNT(*) FROM os_task_outage WHERE task_id=?", incident), "the cancelled outage is linked again");
            }
            assertEquals(1, events(h, incident, "outage.recorded"), "a second outage.recorded event was written");
        } finally {
            cancelAll(h, ci);
        }
    }

    /** Round 2 F2: with the incident summary hidden, the outage page heading is the bare record number. */
    static void qaRound2HiddenSummaryHeading(WorkflowSupport h) throws Exception {
        h.account(AGENT, "agent");
        String summary = "Heading check " + id().substring(0, 8);
        String incident = TypedRelationshipsAcceptance.record(h, "incident", summary),
                number = result(h.get("/api/now/table/incident/" + incident, auth("admin"))).get("number").toString();
        assertEquals(number + ": " + summary, heading(html(h.get("/record/incident/" + incident + "/outages", auth(AGENT)))));
        var original = restrict(h, "incident", "field_rules", map("short_description", map("type", "string", "read_roles", List.of("admin"))));
        try {
            assertEquals(number, heading(html(h.get("/record/incident/" + incident + "/outages", auth(AGENT)))));
            assertEquals(number + ": " + summary, heading(html(h.get("/record/incident/" + incident + "/outages", auth("admin")))));
        } finally {
            ReferencePickerAcceptance.writeSchema(h, "incident", original);
        }
    }

    /** Round 3 F1: replaying an identical create after the item was edited returns the same outage, not a 409. */
    static void qaRound3ReplayAfterItemEdit(WorkflowSupport h) throws Exception {
        h.account(AGENT, "agent");
        String ci = TypedRelationshipsAcceptance.record(h, "cmdb_ci", "Replay edit item"),
                incident = TypedRelationshipsAcceptance.record(h, "incident", "Replay after edit"),
                summary = "Replay edit " + id().substring(0, 8);
        var body = create(ci, System.currentTimeMillis() - 300_000, summary);
        try {
            String outage = objects(result(h.json("POST", api("incident", incident), body, auth(AGENT))).get("outages")).getFirst().get("outage_id").toString();
            result(h.json("PATCH", "/api/now/table/cmdb_ci/" + ci, map("short_description", "Replay edit item renamed"), auth("admin")));
            var replay = h.json("POST", api("incident", incident), body, auth(AGENT));
            assertEquals(200, replay.statusCode(), () -> "replayed create after item edit: " + new String(replay.body()));
            assertEquals(List.of(outage), outages(result(replay)));
            try (var db = h.store.open()) {
                assertEquals(1, db.count("SELECT COUNT(*) FROM os_ci_outage WHERE record_id=? AND summary=?", ci, summary), "outages for the summary");
                assertEquals(1, db.count("SELECT COUNT(*) FROM os_task_outage WHERE task_id=?", incident), "links on the incident");
            }
            assertEquals(1, events(h, incident, "outage.recorded"), "outage.recorded events");
            var different = new LinkedHashMap<>(body);
            different.put("summary", summary + " changed");
            var conflict = h.json("POST", api("incident", incident), different, auth(AGENT));
            assertEquals(409, conflict.statusCode(), () -> "same request with different summary: " + new String(conflict.body()));
        } finally {
            cancelAll(h, ci);
        }
    }

    /** Round 4 F1: a create replay matches the record it was made from, so its request identity cannot record onto another record. */
    static void qaRound4RequestIdentityAcrossRecords(WorkflowSupport h) throws Exception {
        h.account(AGENT, "agent");
        String ci = TypedRelationshipsAcceptance.record(h, "cmdb_ci", "Request identity item"),
                first = TypedRelationshipsAcceptance.record(h, "incident", "Request identity first"),
                second = TypedRelationshipsAcceptance.record(h, "incident", "Request identity second"),
                third = TypedRelationshipsAcceptance.record(h, "incident", "Request identity third");
        var body = create(ci, System.currentTimeMillis() - 300_000, "Request identity " + id().substring(0, 8));
        try {
            String outage = objects(result(h.json("POST", api("incident", first), body, auth(AGENT))).get("outages")).getFirst().get("outage_id").toString();
            var same = h.json("POST", api("incident", first), body, auth(AGENT));
            assertEquals(200, same.statusCode(), () -> "same-record replay: " + new String(same.body()));
            assertEquals(List.of(outage), outages(result(same)));
            var other = h.json("POST", api("incident", second), body, auth(AGENT));
            // The item page's own create exposes its request identity; a task create must not adopt it.
            var itemBody = ServiceOutagesAcceptance.body("outage", ServiceStatusAcceptance.at(System.currentTimeMillis() - 60_000), "");
            String itemOutage = ServiceOutagesAcceptance.create(h, ci, "outage", itemBody.get("begin").toString(), "").get("outage_id").toString();
            var page = result(h.get(ServiceOutagesAcceptance.api(ci), auth("admin")));
            var taskBody = new LinkedHashMap<>(itemBody);
            taskBody.remove("record_revision");
            taskBody.put("ci", ci);
            taskBody.put("request_id", ServiceOutagesAcceptance.entry(page, itemOutage).get("request_id"));
            var adopted = h.json("POST", api("incident", third), taskBody, auth(AGENT));
            long secondLinks, thirdLinks;
            try (var db = h.store.open()) {
                secondLinks = db.count("SELECT COUNT(*) FROM os_task_outage WHERE task_id=?", second);
                thirdLinks = db.count("SELECT COUNT(*) FROM os_task_outage WHERE task_id=?", third);
            }
            int secondEvents = events(h, second, "outage.recorded"), thirdEvents = events(h, third, "outage.recorded");
            assertAll(
                    () -> assertEquals(409, other.statusCode(), () -> "case 1, replay onto another incident: " + new String(other.body())),
                    () -> assertEquals(0, secondLinks, "case 1, links on the second incident"),
                    () -> assertEquals(0, secondEvents, "case 1, outage.recorded events on the second incident"),
                    () -> assertEquals(409, adopted.statusCode(), () -> "case 2, task create reusing the item page's request identity: " + new String(adopted.body())),
                    () -> assertEquals(0, thirdLinks, "case 2, links on the third incident"),
                    () -> assertEquals(0, thirdEvents, "case 2, outage.recorded events on the third incident"));
        } finally {
            cancelAll(h, ci);
        }
    }

    /** Round 5 F1: a request identity owned by another record is refused without claiming the evidence differs. */
    static void qaRound5ForeignIdentityMessage(WorkflowSupport h) throws Exception {
        h.account(AGENT, "agent");
        String ci = TypedRelationshipsAcceptance.record(h, "cmdb_ci", "Foreign identity item"),
                first = TypedRelationshipsAcceptance.record(h, "incident", "Foreign identity first"),
                second = TypedRelationshipsAcceptance.record(h, "incident", "Foreign identity second"),
                summary = "Foreign identity " + id().substring(0, 8);
        var body = create(ci, System.currentTimeMillis() - 300_000, summary);
        try {
            result(h.json("POST", api("incident", first), body, auth(AGENT)));
            var other = h.json("POST", api("incident", second), body, auth(AGENT));
            String otherBody = new String(other.body());
            var different = new LinkedHashMap<>(body);
            different.put("summary", summary + " changed");
            var conflict = h.json("POST", api("incident", first), different, auth(AGENT));
            String conflictBody = new String(conflict.body());
            assertAll(
                    () -> assertEquals(409, other.statusCode(), () -> "identical body on another incident: " + otherBody),
                    () -> assertFalse(otherBody.contains("different outage evidence"), () -> "identical evidence reported as different: " + otherBody),
                    () -> assertEquals(409, conflict.statusCode(), () -> "same request with different summary: " + conflictBody),
                    () -> assertTrue(conflictBody.contains("different outage evidence"), () -> "different evidence message: " + conflictBody));
        } finally {
            cancelAll(h, ci);
        }
    }

    private static String heading(String page) {
        var match = java.util.regex.Pattern.compile("<h1>(.*?)</h1>", java.util.regex.Pattern.DOTALL).matcher(page);
        assertTrue(match.find(), page);
        return match.group(1);
    }
}
