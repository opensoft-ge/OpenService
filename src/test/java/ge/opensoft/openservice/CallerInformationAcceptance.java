package ge.opensoft.openservice;

import static ge.opensoft.openservice.Values.*;
import static ge.opensoft.openservice.WorkflowSupport.*;

import static org.junit.jupiter.api.Assertions.*;

import java.net.http.HttpResponse;
import java.util.*;
import java.util.concurrent.*;

final class CallerInformationAcceptance {
    private static final String REPORTS = "/api/openservice/reported-incidents",
            TABLE = "/api/now/table/incident/";
    private final WorkflowSupport h;
    private final String admin = auth("admin"),
            agent = auth("InfoDesk"),
            caller = auth("InfoCaller"),
            other = auth("OtherCaller");

    private CallerInformationAcceptance(WorkflowSupport h) {
        this.h = h;
    }

    static void run(WorkflowSupport h) throws Exception {
        new CallerInformationAcceptance(h).journey();
    }

    private static Map<String, Object> result(HttpResponse<byte[]> r, int status) {
        assertEquals(status, r.statusCode(), html(r));
        return object(parsed(r).get("result"));
    }

    private String report() throws Exception {
        return result(
                        h.json(
                                "POST",
                                REPORTS,
                                map(
                                        "short_description",
                                        "VPN issue",
                                        "description",
                                        "Remote access failed",
                                        "key",
                                        id()),
                                caller),
                        201)
                .get("incident_id")
                .toString();
    }

    private Map<String, Object> receipt(String id) throws Exception {
        return result(h.get(REPORTS + "/" + id, caller), 200);
    }

    private String family(String id) {
        return "/api/openservice/incidents/" + id + "/family";
    }

    private Map<String, Object> view(String id) throws Exception {
        return object(result(h.get(family(id), agent), 200).get("caller_request"));
    }

    private void state(String id, String target) throws Exception {
        result(h.json("PATCH", TABLE + id, map("state", target), admin), 200);
    }

    private Map<String, Object> ask(String id, int total) throws Exception {
        return map(
                "operation",
                "ask_caller",
                "revision",
                receipt(id).get("revision"),
                "question",
                "Which VPN gateway failed?",
                "max_attempts",
                total,
                "wait_days",
                1);
    }

    private void reply(String id, Map<String, Object> msg, String who) throws Exception {
        result(h.json("POST", REPORTS + "/" + id, msg, who), 200);
    }

    private long due(String id) throws Exception {
        try (var db = h.store.open()) {
            return ((Number)
                            db.one("SELECT next_at FROM os_caller_request WHERE incident_id=?", id)
                                    .get("next_at"))
                    .longValue();
        }
    }

    private void tick(long when) throws Exception {
        try (var db = h.store.open()) {
            CallerInformation.tick(db, when);
            assertNull(db.viewerId);
            assertNull(db.viewerRole);
            db.connection.commit();
        }
    }

    private String link(String id, String kind) throws Exception {
        try (var db = h.store.open()) {
            return "/api/openservice/notifications/"
                    + db.one(
                                    "SELECT notice_id FROM os_notice_target WHERE target_id=? AND"
                                            + " kind=? LIMIT 1",
                                    id,
                                    kind)
                            .get("notice_id")
                    + "/context";
        }
    }

    private void sql(String statement, Object... params) throws Exception {
        try (var db = h.store.open()) {
            db.update(statement, params);
            db.connection.commit();
        }
    }

    private int count(String statement, Object... params) throws Exception {
        try (var db = h.store.open()) {
            return (int) db.count(statement, params);
        }
    }

    private void journey() throws Exception {
        h.account("InfoDesk", "agent");
        h.account("InfoCaller", "requester");
        h.account("OtherCaller", "requester");
        assertEquals(
                302,
                h.protectedForm("/admin/starter-desk", map("operation", "install"), admin)
                        .statusCode());
        String id = report(), url = family(id);
        assertEquals(false, view(id).get("can_ask"));
        assertEquals(409, h.json("POST", url, ask(id, 2), agent).statusCode());
        state(id, "2");
        assertEquals(true, view(id).get("can_ask"));
        var input = ask(id, 2);
        assertEquals(400, h.json("POST", url, map("operation", "ask_caller"), agent).statusCode());
        for (var entry :
                map("question", " ", "wait_days", 31, "max_attempts", 0, "revision", -1)
                        .entrySet()) {
            var bad = new LinkedHashMap<>(input);
            bad.put(entry.getKey(), entry.getValue());
            assertEquals(
                    entry.getKey().equals("revision") ? 409 : 400,
                    h.json("POST", url, bad, agent).statusCode());
        }
        assertEquals(403, h.json("POST", url, input, caller).statusCode());
        var reply = map("body", "Home gateway", "key", id());
        reply(
                id, reply,
                caller); // A replay of an earlier answer must not consume a later question.
        result(h.json("POST", url, input, agent), 200);
        assertEquals(409, h.json("POST", url, input, agent).statusCode());
        assertEquals(1, object(receipt(id).get("caller_response")).get("attempts"));
        assertTrue(
                html(h.get("/reported-incidents/" + id, caller))
                        .contains("Which VPN gateway failed?"));
        String notice = link(id, "caller_report");
        assertEquals("/reported-incidents/" + id, result(h.get(notice, caller), 200).get("url"));
        assertEquals(404, h.get(notice, other).statusCode());
        reply(id, reply, caller);
        reply(id, map("body", "Internal desk follow-up is public", "key", id()), agent);
        assertEquals("On hold", receipt(id).get("status"));
        assertEquals(
                404,
                h.json(
                                "POST",
                                REPORTS + "/" + id,
                                map("body", "Other reporter", "key", id()),
                                other)
                        .statusCode());
        long first = due(id);
        tick(first - 1);
        try (var pool = Executors.newFixedThreadPool(2)) {
            Callable<Void> run =
                    () -> {
                        tick(first);
                        return null;
                    };
            for (var future : pool.invokeAll(List.of(run, run))) future.get();
        }
        assertEquals(2, object(receipt(id).get("caller_response")).get("attempts"));
        assertTrue(due(id) > first);
        var answer = map("body", "West gateway failed at 09:00", "key", id());
        reply(id, answer, caller);
        reply(id, answer, caller);
        assertEquals("In progress", receipt(id).get("status"));
        assertNull(view(id).get("plan"));
        assertEquals(
                "/record/incident/" + id + "/family",
                result(h.get(link(id, "caller_desk"), agent), 200).get("url"));
        assertEquals(
                1,
                count(
                        "SELECT COUNT(*) FROM os_event WHERE record_id=? AND"
                                + " action='incident.caller_answered'",
                        id));
        reassigned();
        unreturned();
        restrictions();
        stale();
        changedReporter();
    }

    private void reassigned() throws Exception {
        h.account("NextDesk", "agent");
        String next, adminId;
        Map<String, Object> original;
        try (var db = h.store.open()) {
            next = RecordAccess.owner(db, "NextDesk");
            adminId = RecordAccess.owner(db, "admin");
            db.update(
                    "INSERT INTO os_group_member(group_id,user_id) VALUES(?,?)",
                    StarterDesk.settings(db).get("group_id"),
                    next);
            db.connection.commit();
            original = Service.schema(db, "incident");
        }
        for (String mode : List.of("name", "account", "configured", "inaccessible")) {
            String id = report();
            state(id, "2");
            var data = ask(id, 2);
            // The administrator asks; the record can acquire a different assignee while waiting.
            result(h.json("POST", family(id), data, admin), 200);
            var schema = new LinkedHashMap<>(original);
            if (mode.equals("account"))
                schema.put("field_rules", map("assigned_to", map("type", "account")));
            if (mode.equals("configured"))
                schema.put(
                        "assignment",
                        map("user_field", "assigned_to", "group_field", "assignment_group"));
            ReferencePickerAcceptance.writeSchema(h, "incident", schema);
            try {
                result(
                        h.json(
                                "PATCH",
                                TABLE + id,
                                map(
                                        "assigned_to",
                                        Set.of("account", "configured").contains(mode)
                                                ? next
                                                : "NextDesk"),
                                admin),
                        200);
                if (mode.equals("inaccessible")) {
                    schema.put(
                            "field_rules",
                            map(
                                    "description",
                                    map("type", "string", "read_roles", List.of("admin"))));
                    ReferencePickerAcceptance.writeSchema(h, "incident", schema);
                }
                reply(id, map("body", "My requested update", "key", id()), caller);
                assertEquals("In progress", receipt(id).get("status"));
                if (mode.equals("inaccessible"))
                    assertEquals(
                            0,
                            count(
                                    "SELECT COUNT(*) FROM os_notice_target WHERE kind='caller_desk'"
                                            + " AND target_id=?",
                                    id));
                else {
                    String notice = link(id, "caller_desk");
                    assertEquals(200, h.get(notice, auth("NextDesk")).statusCode());
                    assertEquals(404, h.get(notice, admin).statusCode());
                }
            } finally {
                ReferencePickerAcceptance.writeSchema(h, "incident", original);
            }
        }
        String id = report();
        state(id, "2");
        result(h.json("POST", family(id), ask(id, 2), admin), 200);
        String notice = link(id, "caller_report");
        ProblemInvestigationsAcceptance.access(h, "incident", id, "private", adminId);
        assertEquals(404, h.get(notice, caller).statusCode());
        tick(due(id));
        assertEquals(
                1,
                count(
                        "SELECT COUNT(*) FROM os_caller_request WHERE incident_id=? AND attempts=1"
                                + " AND problem<>''",
                        id));
    }

    private void unreturned() throws Exception {
        String id = report();
        state(id, "2");
        result(h.json("POST", family(id), ask(id, 1), agent), 200);
        long due = due(id);
        sql("UPDATE os_user SET notifications=0 WHERE name='InfoCaller'");
        tick(due);
        assertTrue(object(view(id).get("plan")).get("problem").toString().contains("review"));
        assertNull(receipt(id).get("caller_response"));
        sql("UPDATE os_user SET notifications=1 WHERE name='InfoCaller'");
        tick(due + 3_599_999);
        assertEquals("On hold", receipt(id).get("status"));
        tick(due + 3_600_000);
        tick(due + 3_600_000);
        assertEquals("Resolved", receipt(id).get("status"));
        assertTrue(receipt(id).get("replies").toString().contains("no caller response"));
        assertEquals(
                1,
                count(
                        "SELECT COUNT(*) FROM os_event WHERE record_id=? AND"
                                + " action='incident.caller_no_response'",
                        id));
        result(
                h.json(
                        "POST",
                        REPORTS + "/" + id,
                        map(
                                "operation",
                                "reopen",
                                "revision",
                                receipt(id).get("revision"),
                                "message",
                                "I'm available again"),
                        caller),
                200);
        result(h.json("POST", family(id), ask(id, 1), agent), 200);
        sql("UPDATE os_user SET auth_revision=auth_revision+1 WHERE name='InfoDesk'");
        reply(id, map("body", "My answer while the agent is unavailable", "key", id()), caller);
        assertEquals(1, object(view(id).get("plan")).get("answered"));
        tick(due(id));
        assertEquals("On hold", receipt(id).get("status"));
        state(id, "2");
        assertNull(view(id).get("plan"));
        result(h.json("POST", family(id), ask(id, 1), agent), 200);
        sql("UPDATE os_user SET notifications=0 WHERE name='InfoDesk'");
        int previous =
                count(
                        "SELECT COUNT(*) FROM os_notice_target WHERE target_id=? AND"
                                + " kind='caller_desk'",
                        id);
        reply(id, map("body", "Answer with desk alerts disabled", "key", id()), caller);
        assertEquals("In progress", receipt(id).get("status"));
        assertEquals(
                previous,
                count(
                        "SELECT COUNT(*) FROM os_notice_target WHERE target_id=? AND"
                                + " kind='caller_desk'",
                        id));
    }

    private void restrictions() throws Exception {
        String id = report();
        state(id, "2");
        String url = family(id);
        var input = ask(id, 2);
        String missing = h.add("incident").get("sys_id").toString();
        state(missing, "2");
        assertEquals(false, view(missing).get("can_ask"));
        Map<String, Object> original;
        try (var db = h.store.open()) {
            original = Service.schema(db, "incident");
        }
        var restricted = new LinkedHashMap<>(original);
        restricted.put(
                "field_rules",
                map("comments", map("type", "string", "read_roles", List.of("admin"))));
        ReferencePickerAcceptance.writeSchema(h, "incident", restricted);
        try {
            assertEquals(false, view(id).get("can_ask"));
            assertEquals(403, h.json("POST", url, input, agent).statusCode());
        } finally {
            ReferencePickerAcceptance.writeSchema(h, "incident", original);
        }
        var flow = new LinkedHashMap<>(object(original.get("flow")));
        flow.put("2", List.of("6"));
        restricted = new LinkedHashMap<>(original);
        restricted.put("flow", flow);
        ReferencePickerAcceptance.writeSchema(h, "incident", restricted);
        try {
            assertEquals(false, view(id).get("can_ask"));
            assertEquals(409, h.json("POST", url, input, agent).statusCode());
        } finally {
            ReferencePickerAcceptance.writeSchema(h, "incident", original);
        }
        sql("INSERT INTO os_incident_family(parent_id,child_id) VALUES(?,?)", id, missing);
        assertEquals(409, h.json("POST", url, input, agent).statusCode());
        sql("DELETE FROM os_incident_family WHERE parent_id=?", id);
        var prop =
                map(
                        "operation",
                        "propose",
                        "revision",
                        0,
                        "record_revision",
                        receipt(id).get("revision"),
                        "reason",
                        "Network escalation",
                        "impact",
                        "All offices");
        result(h.json("POST", "/api/openservice/incidents/" + id + "/major", prop, admin), 200);
        assertEquals(false, view(id).get("can_ask"));
        assertEquals(409, h.json("POST", url, ask(id, 1), agent).statusCode());
    }

    private void changedReporter() throws Exception {
        String id = report();
        state(id, "2");
        result(h.json("POST", family(id), ask(id, 2), agent), 200);
        // An ownership correction must never deliver the previous caller's reminder to the new
        // owner.
        sql(
                "UPDATE os_reported_incident SET reporter=(SELECT user_id FROM os_user WHERE"
                        + " name='OtherCaller') WHERE incident_id=?",
                id);
        tick(due(id));
        var plan = object(view(id).get("plan"));
        assertEquals(1, plan.get("attempts"));
        assertFalse(plan.get("problem").toString().isEmpty());
        assertEquals(
                1,
                count(
                        "SELECT COUNT(*) FROM os_notice_target WHERE target_id=? AND"
                                + " kind='caller_report'",
                        id));
    }

    private void stale() throws Exception {
        for (boolean stateMismatch : List.of(false, true)) {
            String id = report();
            state(id, "2");
            result(h.json("POST", family(id), ask(id, 2), agent), 200);
            if (stateMismatch) {
                try (var db = h.store.open()) {
                    var item = Service.record(db, "incident", id);
                    object(item.get("data")).put("state", "2");
                    db.update(
                            "UPDATE os_record SET data=" + db.jsonParameter() + " WHERE sys_id=?",
                            JSON.writeValueAsString(item.get("data")),
                            id);
                    db.connection.commit();
                }
            } else sql("UPDATE os_incident_hold SET reason='vendor' WHERE incident_id=?", id);
            tick(due(id));
            assertNull(view(id).get("plan"));
        }
    }
}
