package ge.opensoft.openservice;

import static ge.opensoft.openservice.Values.*;
import static ge.opensoft.openservice.WorkflowSupport.*;

import static org.junit.jupiter.api.Assertions.*;

import java.net.http.HttpResponse;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;

final class IncidentClosureAcceptance {
    private static final String POLICY = "/api/openservice/incident-closure",
            ADMIN_PAGE = "/admin/incident-closure",
            REPORTS = "/api/openservice/reported-incidents",
            TABLE = "/api/now/table/incident/";
    private final WorkflowSupport h;
    private final String admin = auth("admin"), employee = auth("WindowReporter");

    private IncidentClosureAcceptance(WorkflowSupport h) {
        this.h = h;
    }

    static void run(WorkflowSupport h) throws Exception {
        new IncidentClosureAcceptance(h).journey();
    }

    private static Map<String, Object> result(HttpResponse<byte[]> response, int status) {
        assertEquals(status, response.statusCode(), html(response));
        return object(parsed(response).get("result"));
    }

    private Map<String, Object> report(String id) throws Exception {
        return result(h.get(REPORTS + "/" + id, employee), 200);
    }

    private String create() throws Exception {
        return result(
                        h.json(
                                "POST",
                                REPORTS,
                                map(
                                        "short_description",
                                        "VPN offline",
                                        "description",
                                        "No tunnel",
                                        "key",
                                        id()),
                                employee),
                        201)
                .get("incident_id")
                .toString();
    }

    private void patch(String id, String state) throws Exception {
        result(h.json("PATCH", TABLE + id, map("state", state), admin), 200);
    }

    private void policy(int days, String basis, String calendar) throws Exception {
        var rev = result(h.get(POLICY, admin), 200).get("revision");
        result(
                h.json(
                        "POST",
                        POLICY,
                        map("revision", rev, "days", days, "basis", basis, "calendar", calendar),
                        admin),
                200);
    }

    private long due(String id) throws Exception {
        return Instant.parse(report(id).get("closure_due").toString()).toEpochMilli();
    }

    private void tick(long now) throws Exception {
        try (var db = h.store.open()) {
            IncidentClosure.tick(db, now);
            assertNull(db.viewerId);
            assertNull(db.viewerRole);
            db.connection.commit();
        }
    }

    private void journey() throws Exception {
        h.account("WindowReporter", "requester");
        h.account("WindowOutsider", "requester");
        assertEquals(
                302,
                h.protectedForm("/admin/starter-desk", map("operation", "install"), admin)
                        .statusCode());
        assertTrue(html(h.get("/workspace/incident", admin)).contains("Incident closure policy"));
        assertEquals(403, h.get(POLICY, employee).statusCode());
        assertEquals(403, h.json("POST", POLICY, map(), employee).statusCode());
        assertEquals(200, h.get(ADMIN_PAGE, admin).statusCode());
        assertEquals(400, h.json("POST", POLICY, map(), admin).statusCode());
        var spec = map("revision", 0, "days", 1, "basis", "resolution", "calendar", "calendar");
        for (var invalid : map("days", "91", "basis", "unknown", "calendar", "local").entrySet()) {
            var input = new LinkedHashMap<>(spec);
            input.put(invalid.getKey(), invalid.getValue());
            assertEquals(400, h.json("POST", POLICY, input, admin).statusCode());
        }
        String a = create();
        patch(a, "2");
        patch(a, "6");
        assertNull(report(a).get("closure_due"));
        assertEquals(302, h.protectedForm(ADMIN_PAGE, spec, admin).statusCode());
        assertEquals(409, h.json("POST", POLICY, spec, admin).statusCode());
        assertNull(report(a).get("closure_due"));
        patch(a, "2");
        patch(a, "6");
        long first = due(a);
        policy(2, "activity", "weekdays");
        var reply = map("body", "Checking with staff", "key", id());
        result(h.json("POST", REPORTS + "/" + a, reply, employee), 200);
        assertEquals(first, due(a));
        tick(first - 1);
        assertTrue(html(h.get("/reported-incidents/" + a, employee)).contains("Resolution window"));
        result(
                h.json(
                        "POST",
                        REPORTS + "/" + a,
                        map(
                                "operation",
                                "reopen",
                                "revision",
                                report(a).get("revision"),
                                "message",
                                "Still unavailable"),
                        employee),
                200);
        tick(first);
        assertEquals("In progress", report(a).get("status"));
        assertNull(report(a).get("closure_due"));
        patch(a, "6");
        long second = due(a);
        var newReply = map("body", "Trying again", "key", id());
        result(h.json("POST", REPORTS + "/" + a, newReply, employee), 200);
        long extended = due(a);
        assertTrue(extended > second);
        result(h.json("POST", REPORTS + "/" + a, newReply, employee), 200);
        assertEquals(extended, due(a));
        result(h.json("PATCH", TABLE + a, map("short_description", "New observation"), admin), 200);
        extended = due(a);
        try (var db = h.store.open()) {
            db.update("UPDATE os_incident_close_policy SET auth_revision=auth_revision+10");
            db.connection.commit();
        }
        tick(extended);
        assertEquals("Resolved", report(a).get("status"));
        assertTrue(html(h.get(ADMIN_PAGE, admin)).contains("Automatic closure is paused"));
        policy(3, "resolution", "calendar");
        assertEquals(extended, due(a));
        Map<String, Object> schema;
        try (var db = h.store.open()) {
            schema = Service.schema(db, "incident");
        }
        var guarded = new LinkedHashMap<>(schema);
        guarded.put("record_roles", map("update", List.of("agent")));
        ReferencePickerAcceptance.writeSchema(h, "incident", guarded);
        try {
            tick(extended);
            assertEquals("Resolved", report(a).get("status"));
            assertTrue(
                    html(h.get(ADMIN_PAGE, admin))
                            .contains("Current record access or workflow rules prevent closure"));
        } finally {
            ReferencePickerAcceptance.writeSchema(h, "incident", schema);
        }
        tick(extended + 3_599_999L);
        assertEquals("Resolved", report(a).get("status"));
        final long retryAt = extended + 3_600_000L;
        try (var workers = Executors.newFixedThreadPool(2)) {
            var runs =
                    workers.invokeAll(
                            List.of(
                                    (Callable<Void>)
                                            () -> {
                                                tick(retryAt);
                                                return null;
                                            },
                                    () -> {
                                        tick(retryAt);
                                        return null;
                                    }));
            for (var run : runs) run.get();
        }
        assertEquals("Closed", report(a).get("status"));
        assertNull(report(a).get("closure_due"));
        assertEquals(true, report(a).get("can_followup"));
        var follow =
                map(
                        "operation",
                        "followup",
                        "revision",
                        report(a).get("revision"),
                        "short_description",
                        "VPN failed again",
                        "description",
                        "Different symptoms");
        var stale = new LinkedHashMap<>(follow);
        stale.put("revision", 0);
        String url = REPORTS + "/" + a;
        assertEquals(409, h.json("POST", url, stale, employee).statusCode());
        assertEquals(409, h.json("POST", url, follow, admin).statusCode());
        assertEquals(404, h.json("POST", url, follow, auth("WindowOutsider")).statusCode());
        assertEquals(400, h.json("POST", url, map("operation", "followup"), employee).statusCode());
        var restricted = new LinkedHashMap<>(schema);
        restricted.put(
                "field_rules", map("state", map("type", "string", "read_roles", List.of("admin"))));
        ReferencePickerAcceptance.writeSchema(h, "incident", restricted);
        try {
            assertEquals(false, report(a).get("can_followup"));
            assertNull(report(a).get("closure_due"));
            assertEquals(409, h.json("POST", url, follow, employee).statusCode());
        } finally {
            ReferencePickerAcceptance.writeSchema(h, "incident", schema);
        }
        String b;
        try (var workers = Executors.newFixedThreadPool(2)) {
            Callable<Map<String, Object>> submit =
                    () -> result(h.json("POST", url, follow, employee), 201);
            var runs = workers.invokeAll(List.of(submit, submit));
            b = runs.getFirst().get().get("incident_id").toString();
            assertEquals(b, runs.getLast().get().get("incident_id"));
        }
        assertEquals(b, report(a).get("next_report"));
        assertEquals(a, report(b).get("previous_report"));
        assertEquals(false, report(a).get("can_followup"));
        assertEquals("New", report(b).get("status"));
        assertEquals(
                302, h.protectedForm("/reported-incidents/" + a, follow, employee).statusCode());
        var different = new LinkedHashMap<>(follow);
        different.put("description", "Another request");
        assertEquals(409, h.json("POST", url, different, employee).statusCode());
        String owner = KnowledgeReviewsAcceptance.accountId(h.store, "admin");
        ProblemInvestigationsAcceptance.access(h, "incident", b, "private", owner);
        assertNull(report(a).get("next_report"));
        assertEquals(404, h.json("POST", url, follow, employee).statusCode());
        ProblemInvestigationsAcceptance.access(h, "incident", b, "workspace", "");
        patch(b, "2");
        patch(b, "6");
        String candidate = create();
        String major = "/api/openservice/incidents/" + candidate + "/major";
        var propose =
                map(
                        "operation",
                        "propose",
                        "revision",
                        0,
                        "record_revision",
                        report(candidate).get("revision"),
                        "impact",
                        "Campus access",
                        "reason",
                        "Incident command required");
        result(h.json("POST", major, propose, admin), 200);
        patch(candidate, "2");
        patch(candidate, "6");
        assertNull(report(candidate).get("closure_due"));
        String ordinary = create();
        // Exercise the worker against an imported, stale timer whose record no longer qualifies.
        try (var db = h.store.open()) {
            for (String target : List.of(candidate, ordinary))
                db.update(
                        "INSERT INTO os_incident_timer SELECT"
                            + " ?,days,basis,calendar,policy_revision,resolved_at,due_at,0,'' FROM"
                            + " os_incident_timer WHERE incident_id=?",
                        target,
                        b);
            db.connection.commit();
        }
        tick(1);
        assertEquals("Resolved", report(candidate).get("status"));
        assertEquals("New", report(ordinary).get("status"));
        patch(candidate, "7");
        assertEquals(false, report(candidate).get("can_followup"));
        policy(0, "resolution", "calendar");
        assertNull(report(b).get("closure_due"));
        var friday = Instant.parse("2026-11-20T22:45:00Z");
        assertEquals(
                Instant.parse("2026-11-24T22:45:00Z"),
                Instant.ofEpochMilli(
                        IncidentClosure.deadline(friday.toEpochMilli(), 2, "weekdays")));
        try (var db = h.store.open()) {
            assertEquals(
                    1,
                    db.count(
                            "SELECT COUNT(*) FROM os_event WHERE record_id=? AND"
                                    + " action='incident.auto_closed' AND actor='admin'",
                            a));
            assertEquals(
                    1,
                    db.count(
                            "SELECT COUNT(*) FROM os_event WHERE record_id=? AND"
                                    + " action='incident.followup_created'",
                            a));
            assertEquals(0, db.count("SELECT COUNT(*) FROM os_incident_timer"));
        }
    }
}
