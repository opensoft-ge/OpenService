package ge.opensoft.openservice;

import static ge.opensoft.openservice.Values.*;
import static ge.opensoft.openservice.WorkflowSupport.*;
import static ge.opensoft.openservice.EmployeeCasesAcceptance.result;
import static org.junit.jupiter.api.Assertions.*;

import java.time.Instant;
import java.util.*;

/** Employees check published service status, follow a service and learn when its outages start, end or are withdrawn. */
final class ServiceStatusAcceptance {
    private static final String EMPLOYEE = "StatusEmployee", QUIET = "StatusQuiet", LEAVER = "StatusLeaver", READER = "StatusReader", OPERATOR = "StatusOperator";
    private static final String BOARD = "/api/openservice/service-status";
    private final WorkflowSupport h;
    private String ci;

    private ServiceStatusAcceptance(WorkflowSupport h) {
        this.h = h;
    }

    static void run(WorkflowSupport h) throws Exception {
        new ServiceStatusAcceptance(h).journey();
    }

    static String at(long millis) {
        return Instant.ofEpochMilli(millis).toString();
    }

    static String settingsPath(String ci) {
        return "/api/openservice/configuration-items/" + ci + "/status-page";
    }

    static Map<String, Object> publish(WorkflowSupport h, String ci, int revision, String label, boolean details, boolean published) throws Exception {
        return result(h.json("POST", settingsPath(ci), map("revision", revision, "label", label, "details", details, "published", published), auth("admin")));
    }

    private int status(String method, String path, Object body, String user) throws Exception {
        return (method.equals("GET") ? h.get(path, auth(user)) : h.json(method, path, body, auth(user))).statusCode();
    }

    private Map<String, Object> board(String user) throws Exception {
        return result(h.get(BOARD, auth(user)));
    }

    private Map<String, Object> service(String user) throws Exception {
        return result(h.get(BOARD + "/" + ci, auth(user)));
    }

    private Map<String, Object> follow(String user, Object following) throws Exception {
        return result(h.json("POST", BOARD + "/" + ci, map("following", following), auth(user)));
    }

    private Map<String, Object> outage(String kind, long begin, long end, String summary) throws Exception {
        var body = ServiceOutagesAcceptance.body(kind, at(begin), end == 0 ? "" : at(end));
        body.put("summary", summary);
        var response = h.json("POST", ServiceOutagesAcceptance.api(ci), body, auth(OPERATOR));
        return result(response);
    }

    private void change(String outage, String operation, long end) throws Exception {
        var command = ServiceOutagesAcceptance.command(h, ci, outage, operation);
        if (operation.equals("close")) command.put("end", at(end));
        result(h.json("POST", ServiceOutagesAcceptance.api(ci), command, auth(OPERATOR)));
    }

    private List<String> notices(String user) throws Exception {
        var messages = new ArrayList<String>();
        for (var notice : SlaAlertsAcceptance.notices(h, user))
            if (notice.get("message").toString().startsWith("Payroll: ")) messages.add(notice.get("message").toString());
        return messages;
    }

    private static Map<String, Object> only(Object rows, String key, Object value) {
        var matches = objects(rows).stream().filter(row -> Objects.equals(row.get(key), value)).toList();
        assertEquals(1, matches.size(), rows.toString());
        return matches.getFirst();
    }

    private static String day(Map<String, Object> service, long instant) {
        return only(service.get("days"), "date", at(instant).substring(0, 10)).get("status").toString();
    }

    private void journey() throws Exception {
        for (var account : List.of(List.of(EMPLOYEE, "requester"), List.of(QUIET, "requester"), List.of(LEAVER, "requester"), List.of(READER, "reader"), List.of(OPERATOR, "agent")))
            h.account(account.get(0), account.get(1));
        ci = ServiceOutagesAcceptance.ci(h);
        long now = System.currentTimeMillis();

        // Nothing is shown to employees until an administrator publishes the service.
        assertEquals(List.of(), board(EMPLOYEE).get("services"));
        assertEquals(404, status("GET", BOARD + "/" + ci, null, EMPLOYEE));
        assertEquals(404, status("POST", BOARD + "/" + ci, map("following", true), EMPLOYEE));
        var unpublished = outage("outage", now - 3_600_000, now - 1_800_000, "Before publication");
        assertEquals(List.of(), notices(EMPLOYEE));

        // Only administrators publish, with reviewed fields and the current revision.
        assertEquals(403, status("POST", settingsPath(ci), map("revision", 0, "label", "Payroll", "details", false, "published", true), OPERATOR));
        assertEquals(403, status("POST", settingsPath(ci), map("revision", 0, "label", "Payroll", "details", false, "published", true), EMPLOYEE));
        assertEquals(404, status("POST", settingsPath(id()), map("revision", 0, "label", "Payroll", "details", false, "published", true), "admin"));
        assertEquals(400, status("POST", settingsPath(ci), map("revision", 0, "label", "Payroll", "published", true), "admin"));
        assertEquals(409, status("POST", settingsPath(ci), map("revision", 3, "label", "Payroll", "details", false, "published", true), "admin"));
        assertEquals(400, status("POST", settingsPath(ci), map("revision", 0, "label", "Payroll", "details", "no", "published", true), "admin"));
        assertEquals(400, status("POST", settingsPath(ci), map("revision", 0, "label", "Payroll", "details", false, "published", "yes"), "admin"));
        assertEquals(400, status("POST", settingsPath(ci), map("revision", 0, "label", " ", "details", false, "published", true), "admin"));
        var settings = publish(h, ci, 0, "Payroll", false, true);
        assertTrue(objects(settings.remove("parents")).stream().noneMatch(row -> ci.equals(row.get("record_id"))));
        assertEquals(map("label", "Payroll", "details", 0, "published", 1, "revision", 1, "offering_of", "", "followers", 0L, "offerings", List.of()), normalize(settings));
        assertEquals(409, status("POST", settingsPath(ci), map("revision", 0, "label", "Payroll", "details", false, "published", true), "admin"));
        var outages = result(h.get(ServiceOutagesAcceptance.api(ci), auth(OPERATOR)));
        assertEquals(false, outages.get("can_publish"));
        assertEquals("Payroll", object(outages.get("status_page")).get("label"));

        // Every signed-in role can read the board; an earlier, ended outage is history only.
        var services = board(READER).get("services");
        assertEquals(map("record_id", ci, "label", "Payroll", "following", false, "status", "no_issues", "status_label", "No issues"), only(services, "record_id", ci));
        var detail = service(EMPLOYEE);
        assertEquals(90, objects(detail.get("days")).size());
        assertEquals("outage", day(detail, now - 3_600_000));
        assertEquals("no_issues", day(detail, now - 30L * ServiceStatus.DAY));
        assertEquals(1, objects(detail.get("entries")).size());

        // Following is a personal, idempotent choice; any boolean other than true or false is refused.
        assertEquals(400, status("POST", BOARD + "/" + ci, map("following", "yes"), EMPLOYEE));
        assertEquals(400, status("POST", BOARD + "/" + ci, map("following", true, "extra", 1), EMPLOYEE));
        assertEquals(true, follow(EMPLOYEE, true).get("following"));
        assertEquals(true, follow(EMPLOYEE, true).get("following"));
        for (String user : List.of(QUIET, LEAVER, READER)) follow(user, true);
        assertEquals(false, service(OPERATOR).get("following"));
        assertEquals(true, only(board(EMPLOYEE).get("services"), "record_id", ci).get("following"));
        assertEquals(4L, ((Number) object(result(h.get(ServiceOutagesAcceptance.api(ci), auth("admin"))).get("status_page")).get("followers")).longValue());
        try (var db = h.store.open()) {
            db.update("UPDATE os_user SET notifications=0 WHERE name=?", QUIET);
            db.update("UPDATE os_user SET active=0 WHERE name=?", LEAVER);
            db.connection.commit();
        }

        // A staff-recorded outage reaches followers whose notifications are on; staff detail stays private.
        long begin = now - 600_000;
        String failure = outage("outage", begin, 0, "Payslips cannot be opened").get("outage_id").toString();
        String started = "Payroll: Outage since " + at(begin) + ".";
        assertEquals(List.of(started), notices(EMPLOYEE));
        assertEquals(List.of(started), notices(READER));
        assertEquals(List.of(), notices(QUIET));
        try (var db = h.store.open()) {
            assertEquals(0, db.count("SELECT COUNT(*) FROM os_notice n JOIN os_user u ON u.user_id=n.user_id WHERE u.name=?", LEAVER));
        }
        var notice = SlaAlertsAcceptance.notices(h, EMPLOYEE).stream().filter(n -> n.get("message").equals(started)).findFirst().orElseThrow();
        assertEquals("/service-status/" + ci, result(h.get("/api/openservice/notifications/" + notice.get("notice_id") + "/context", auth(EMPLOYEE))).get("url"));
        var current = board(EMPLOYEE);
        var issue = only(current.get("current"), "record_id", ci);
        assertEquals(map("record_id", ci, "service", "Payroll", "kind", "outage", "kind_label", "Outage", "status", "ongoing", "begin", at(begin), "end", "", "message", ""), issue);
        assertEquals("outage", only(current.get("services"), "record_id", ci).get("status"));
        String text = new String(h.get(BOARD, auth(EMPLOYEE)).body());
        assertFalse(text.contains("Verified actual impact"), text);
        assertFalse(text.contains("Payslips cannot be opened"), text);

        // Publishing summaries shows the staff message; evidence is never exposed.
        publish(h, ci, 1, "Payroll", true, true);
        assertEquals("Payslips cannot be opened", only(board(EMPLOYEE).get("current"), "record_id", ci).get("message"));
        assertFalse(new String(h.get(BOARD + "/" + ci, auth(EMPLOYEE)).body()).contains("Verified actual impact"));

        // A second, same-day outage and a degradation never lower the day's worst status.
        String partial = outage("degradation", now - 300_000, 0, "Slow approvals").get("outage_id").toString();
        assertEquals("outage", service(EMPLOYEE).get("status"));
        outage("outage", now - 1_200_000, now - 900_000, "Brief earlier failure");
        assertEquals("outage", day(service(EMPLOYEE), begin));

        // Planned maintenance within five days is announced and listed; later maintenance is only on the service page.
        long soon = now + 2 * ServiceStatus.DAY, later = now + 7 * ServiceStatus.DAY;
        outage("planned", soon, soon + 3_600_000, "Database upgrade");
        String distant = outage("planned", later, later + 3_600_000, "Datacentre move").get("outage_id").toString();
        var planned = board(EMPLOYEE).get("planned");
        assertEquals("Database upgrade", only(planned, "record_id", ci).get("message"));
        assertEquals("scheduled", only(planned, "record_id", ci).get("status"));
        assertTrue(objects(service(EMPLOYEE).get("entries")).stream().anyMatch(e -> e.get("message").equals("Datacentre move") && e.get("status").equals("scheduled")));
        assertTrue(notices(EMPLOYEE).contains("Payroll: Planned maintenance scheduled from " + at(soon) + " until " + at(soon + 3_600_000) + "."));

        // Recovery and withdrawal are announced; withdrawing an entry that already ended is not.
        long recovered = System.currentTimeMillis() - 1000;
        change(failure, "close", recovered);
        change(partial, "close", recovered);
        change(distant, "cancel", 0);
        var messages = notices(EMPLOYEE);
        assertTrue(messages.contains("Payroll: Outage ended at " + at(recovered) + "."), messages.toString());
        assertTrue(messages.contains("Payroll: Planned maintenance entry withdrawn."), messages.toString());
        int before = messages.size();
        change(unpublished.get("outage_id").toString(), "cancel", 0);
        assertEquals(before, notices(EMPLOYEE).size());
        var restored = board(EMPLOYEE);
        assertTrue(objects(restored.get("current")).isEmpty());
        assertEquals("no_issues", only(restored.get("services"), "record_id", ci).get("status"));
        assertEquals("outage", day(service(EMPLOYEE), begin));

        // Unfollowing stops updates for that person only.
        assertEquals(false, follow(READER, false).get("following"));
        int reader = notices(READER).size();
        outage("degradation", System.currentTimeMillis() - 1000, 0, "Slow exports");
        assertEquals(before + 1, notices(EMPLOYEE).size());
        assertEquals(reader, notices(READER).size());

        // Unpublishing hides the service and its notification links, and stops announcements.
        publish(h, ci, 2, "Payroll", true, false);
        assertTrue(objects(board(EMPLOYEE).get("services")).isEmpty());
        assertTrue(objects(board(EMPLOYEE).get("current")).isEmpty());
        assertEquals(404, status("GET", BOARD + "/" + ci, null, EMPLOYEE));
        assertEquals(404, status("GET", "/api/openservice/notifications/" + notice.get("notice_id") + "/context", null, EMPLOYEE));
        int hidden = notices(EMPLOYEE).size();
        outage("outage", System.currentTimeMillis() - 1000, 0, "Unpublished failure");
        assertEquals(hidden, notices(EMPLOYEE).size());

        // The employee report form shows current published issues.
        publish(h, ci, 3, "Payroll", false, true);
        String form = new String(h.get("/reported-incidents", auth(EMPLOYEE)).body());
        assertTrue(form.contains("Current service issues"), form);
        assertTrue(form.contains("Payroll"), form);
    }

    private static Map<String, Object> normalize(Map<String, Object> settings) {
        var copy = new LinkedHashMap<>(settings);
        copy.put("followers", ((Number) copy.get("followers")).longValue());
        copy.replaceAll((key, value) -> value instanceof Number number && !key.equals("followers") ? number.intValue() : value);
        return copy;
    }

    /** The administrator's status page panel describes what employees see: every scheduled maintenance entry is on the service page, not only the next five days. */
    static void disclosure(WorkflowSupport h) throws Exception {
        String ci = ServiceOutagesAcceptance.ci(h);
        String page = html(h.get("/record/cmdb_ci/" + ci + "/outages", auth("admin")));
        int start = page.indexOf("id=\"status-page\"");
        assertTrue(start >= 0, page);
        String panel = page.substring(start, page.indexOf("</section>", start));
        assertFalse(panel.contains("planned maintenance in the next five days."), panel);
        assertTrue(panel.contains("scheduled maintenance") && panel.contains("service page"), panel);
    }

    /** An ongoing outage stays on the service page however much planned maintenance is scheduled after it. */
    static void ongoingBeyondScheduledLimit(WorkflowSupport h) throws Exception {
        h.account(EMPLOYEE, "requester");
        String ci = ServiceOutagesAcceptance.ci(h);
        long now = System.currentTimeMillis();
        publish(h, ci, 0, "Scheduled", false, true);
        try {
            try (var db = h.store.open()) {
                for (int n = 1; n <= 100; n++)
                    db.update("INSERT INTO os_ci_outage(outage_id,record_id,request_id,fingerprint,kind,summary,begin_ms,end_ms,cancelled,revision) VALUES(?,?,?,?,'planned',?,?,?,0,1)",
                            id(), ci, id(), id(), "Maintenance " + n, now + n * ServiceStatus.DAY, now + n * ServiceStatus.DAY + 3_600_000);
                db.connection.commit();
            }
            ServiceOutagesAcceptance.create(h, ci, "outage", at(now - 600_000), "");
            var service = result(h.get(BOARD + "/" + ci, auth(EMPLOYEE)));
            assertEquals("outage", service.get("status"));
            assertTrue(objects(service.get("entries")).stream().anyMatch(e -> e.get("kind").equals("outage") && e.get("status").equals("ongoing")),
                    "ongoing outage missing from " + objects(service.get("entries")).size() + " entries");
        } finally {
            publish(h, ci, 1, "Scheduled", false, false);
        }
    }

    private static void insert(Store.Db db, String ci, String kind, long begin, long end) throws Exception {
        db.update("INSERT INTO os_ci_outage(outage_id,record_id,request_id,fingerprint,kind,summary,begin_ms,end_ms,cancelled,revision) VALUES(?,?,?,?,?,?,?,?,0,1)",
                id(), ci, id(), id(), kind, kind + " " + begin, begin, end);
    }

    /** A long-running degradation stays listed as ongoing however many entries began after it. */
    static void ongoingBeyondRecentLimit(WorkflowSupport h) throws Exception {
        h.account(EMPLOYEE, "requester");
        String ci = ServiceOutagesAcceptance.ci(h);
        long now = System.currentTimeMillis(), first = now - 9 * ServiceStatus.DAY, last = now - 3_600_000;
        publish(h, ci, 0, "Degraded", false, true);
        try {
            try (var db = h.store.open()) {
                insert(db, ci, "degradation", now - 10 * ServiceStatus.DAY, 0);
                for (int n = 0; n < 100; n++) {
                    long begin = first + n * (last - first) / 99;
                    insert(db, ci, "outage", begin, begin + 60_000);
                }
                db.connection.commit();
            }
            var service = result(h.get(BOARD + "/" + ci, auth(EMPLOYEE)));
            assertEquals("degradation", service.get("status"));
            var entries = objects(service.get("entries"));
            assertTrue(entries.stream().anyMatch(e -> e.get("kind").equals("degradation") && e.get("status").equals("ongoing")),
                    "ongoing degradation missing from " + entries.size() + " entries");
        } finally {
            publish(h, ci, 1, "Degraded", false, false);
        }
    }

    /** Only the next 100 scheduled entries are listed, nearest first, beside the ongoing one. */
    static void nextScheduledLimit(WorkflowSupport h) throws Exception {
        h.account(EMPLOYEE, "requester");
        String ci = ServiceOutagesAcceptance.ci(h);
        long now = System.currentTimeMillis();
        publish(h, ci, 0, "Upcoming", false, true);
        try {
            try (var db = h.store.open()) {
                for (int n = 1; n <= 101; n++) insert(db, ci, "planned", now + n * ServiceStatus.DAY, now + n * ServiceStatus.DAY + 3_600_000);
                insert(db, ci, "outage", now - 600_000, 0);
                db.connection.commit();
            }
            var entries = objects(result(h.get(BOARD + "/" + ci, auth(EMPLOYEE))).get("entries"));
            assertEquals(100, entries.stream().filter(e -> e.get("status").equals("scheduled")).count());
            assertTrue(entries.stream().anyMatch(e -> e.get("begin").equals(at(now + ServiceStatus.DAY))), "nearest scheduled entry missing");
            assertFalse(entries.stream().anyMatch(e -> e.get("begin").equals(at(now + 101 * ServiceStatus.DAY))), "101st scheduled entry listed");
            assertTrue(entries.stream().anyMatch(e -> e.get("kind").equals("outage") && e.get("status").equals("ongoing")), "ongoing outage missing");
        } finally {
            publish(h, ci, 1, "Upcoming", false, false);
        }
    }

    /** Only the 100 latest-starting entries that ended within the 90 days are listed, beside the ongoing and scheduled ones, latest begin first. */
    static void endedLimit(WorkflowSupport h) throws Exception {
        h.account(EMPLOYEE, "requester");
        String ci = ServiceOutagesAcceptance.ci(h);
        long now = System.currentTimeMillis(), first = now - 80 * ServiceStatus.DAY, last = now - 3_600_000;
        publish(h, ci, 0, "Ended", false, true);
        try {
            try (var db = h.store.open()) {
                for (int n = 0; n <= 100; n++) {
                    long begin = first + n * (last - first) / 100;
                    insert(db, ci, "outage", begin, begin + 60_000);
                }
                insert(db, ci, "degradation", now - 600_000, 0);
                insert(db, ci, "planned", now + ServiceStatus.DAY, now + ServiceStatus.DAY + 3_600_000);
                db.connection.commit();
            }
            var entries = objects(result(h.get(BOARD + "/" + ci, auth(EMPLOYEE))).get("entries"));
            assertEquals(100, entries.stream().filter(e -> e.get("status").equals("ended")).count());
            assertTrue(entries.stream().anyMatch(e -> e.get("begin").equals(at(last))), "latest-starting ended entry missing");
            assertFalse(entries.stream().anyMatch(e -> e.get("begin").equals(at(first))), "earliest-starting ended entry listed");
            assertTrue(entries.stream().anyMatch(e -> e.get("kind").equals("degradation") && e.get("status").equals("ongoing")), "ongoing entry missing");
            assertTrue(entries.stream().anyMatch(e -> e.get("kind").equals("planned") && e.get("status").equals("scheduled")), "scheduled entry missing");
            var begins = entries.stream().map(e -> Instant.parse((String) e.get("begin"))).toList();
            var sorted = new ArrayList<>(begins);
            sorted.sort(Comparator.reverseOrder());
            assertEquals(sorted, begins, "entries not in descending begin order");
        } finally {
            publish(h, ci, 1, "Ended", false, false);
        }
    }

    /** At most 250 services appear, and removing a published service removes its status and followers. */
    static void capacity(WorkflowSupport h) throws Exception {
        h.account(EMPLOYEE, "requester");
        String kept = ServiceOutagesAcceptance.ci(h), removed = ServiceOutagesAcceptance.ci(h);
        var fillers = new ArrayList<String>();
        try {
            capacity(h, kept, removed, fillers);
        } finally {
            // The store is shared across journeys: unpublish the fillers so later publishes stay under the limit.
            try (var db = h.store.open()) {
                for (String extra : fillers) db.update("UPDATE os_status_service SET published=0 WHERE record_id=?", extra);
                db.connection.commit();
            }
        }
    }

    private static void capacity(WorkflowSupport h, String kept, String removed, List<String> fillers) throws Exception {
        try (var db = h.store.open()) {
            PlatformFoundationTest.bind(db);
            // Other journeys may share this store; fill exactly to one below the limit.
            long existing = db.count("SELECT COUNT(*) FROM os_status_service WHERE published=1");
            for (int n = 0; n < 249 - existing; n++) {
                String extra = Service.create(db, "cmdb_ci", map("short_description", "Service " + n), "admin").get("sys_id").toString();
                db.update("INSERT INTO os_status_service(record_id,label,details,published,revision) VALUES(?,?,0,1,1)", extra, "Service " + n);
                fillers.add(extra);
            }
            db.connection.commit();
        }
        publish(h, kept, 0, "Kept", false, true);
        var full = h.json("POST", settingsPath(removed), map("revision", 0, "label", "Removed", "details", false, "published", true), auth("admin"));
        assertEquals(400, full.statusCode(), html(full));
        assertTrue(html(full).contains("At most 250 services can be published"));
        publish(h, kept, 1, "Kept again", false, true);
        publish(h, removed, 0, "Removed", false, false);
        assertEquals(250, objects(result(h.get(BOARD, auth(EMPLOYEE))).get("services")).size());
        publish(h, kept, 2, "Kept", false, false);
        publish(h, removed, 1, "Removed", false, true);
        result(h.json("POST", BOARD + "/" + removed, map("following", true), auth(EMPLOYEE)));
        assertEquals(204, h.json("DELETE", "/api/now/table/cmdb_ci/" + removed, map(), auth("admin")).statusCode());
        assertEquals(404, h.get(BOARD + "/" + removed, auth(EMPLOYEE)).statusCode());
        try (var db = h.store.open()) {
            assertEquals(0, db.count("SELECT COUNT(*) FROM os_status_service WHERE record_id=?", removed));
            assertEquals(0, db.count("SELECT COUNT(*) FROM os_status_subscription WHERE record_id=?", removed));
        }
    }
}
