package ge.opensoft.openservice;

import static ge.opensoft.openservice.Values.*;
import static ge.opensoft.openservice.WorkflowSupport.*;

import static org.junit.jupiter.api.Assertions.*;

import java.util.*;
import java.util.concurrent.*;

final class StandardChangeAcceptance {
    static final String API = "/api/openservice/standard-changes";
    static final String AUTHOR = "StandardAuthor", OPERATOR = "StandardOperator";

    static Map<String, Object> spec(String group) {
        return map(
                "operation",
                "propose",
                "title",
                "Rotate the standby service",
                "implementation",
                "Move the standby service to the alternate host.",
                "impact",
                "Standby capacity reduced during maintenance",
                "backout",
                "Move the standby service to its original host",
                "test",
                "Confirm replication has caught up",
                "impact_score",
                2,
                "likelihood",
                2,
                "tasks",
                "Move standby\nVerify replication",
                "group_id",
                group,
                "reason",
                "Repeated successful maintenance");
    }

    private final WorkflowSupport h;
    private String path;

    private StandardChangeAcceptance(WorkflowSupport h) {
        this.h = h;
    }

    static void run(WorkflowSupport h) throws Exception {
        new StandardChangeAcceptance(h).journey();
    }

    private Map<String, Object> get(String p, String user) throws Exception {
        return TransferAcceptance.result(h.get(p, auth(user)), 200);
    }

    private Map<String, Object> post(String p, Map<String, Object> b, String user)
            throws Exception {
        return TransferAcceptance.result(h.json("POST", p, b, auth(user)), 200);
    }

    private void invalid(String p, Map<String, Object> b, String user, int status)
            throws Exception {
        var response = h.json("POST", p, b, auth(user));
        assertEquals(status, response.statusCode(), html(response));
    }

    private void review(String operation, int version) throws Exception {
        post(
                path,
                map(
                        "operation",
                        operation,
                        "version",
                        version,
                        "decision",
                        "Checked by the change manager"),
                "admin");
    }

    private void nativeState(String record, String state, int status) throws Exception {
        var response =
                h.json(
                        "PATCH",
                        "/api/now/table/change_request/" + record,
                        map("state", state),
                        auth(OPERATOR));
        assertEquals(status, response.statusCode(), html(response));
    }

    private Map<String, Object> launch(int version, String key) {
        return map("operation", "order", "version", version, "key", key);
    }

    private void journey() throws Exception {
        h.account(AUTHOR, "agent");
        h.account(OPERATOR, "agent");
        h.account("StandardEmployee", "requester");
        String group = h.add("sys_user_group").get("sys_id").toString();
        assertTrue(objects(get(API, AUTHOR).get("templates")).isEmpty());
        assertEquals(403, h.get(API, auth("StandardEmployee")).statusCode());
        assertEquals(400, h.get(API + "?page=2", auth(AUTHOR)).statusCode());
        assertEquals(404, h.get(API + "/" + id(), auth(AUTHOR)).statusCode());
        var first = spec(group);
        invalid(API, map("operation", "order"), AUTHOR, 400);
        var costly = new LinkedHashMap<>(first);
        costly.put("likelihood", 5);
        invalid(API, costly, AUTHOR, 400);
        costly.put("likelihood", 1);
        costly.put("tasks", String.join("\n", Collections.nCopies(9, "Step")));
        invalid(API, costly, AUTHOR, 400);
        costly.put("tasks", "Step");
        costly.put("extra", "unknown");
        invalid(API, costly, AUTHOR, 400);
        String template = post(API, first, AUTHOR).get("id").toString();
        path = API + "/" + template;
        assertEquals(400, h.get(path + "?after=x", auth(AUTHOR)).statusCode());
        assertNull(get(path, AUTHOR).get("active"));
        invalid(path, launch(1, id()), OPERATOR, 409);
        invalid(
                path,
                map("operation", "retire", "version", 1, "reason", "Before review"),
                AUTHOR,
                409);
        invalid(
                path,
                map("operation", "approve", "version", 1, "decision", "Not a manager"),
                AUTHOR,
                403);
        invalid(path, map("operation", "unknown", "version", 1), AUTHOR, 400);
        String self = post(API, first, "admin").get("id").toString();
        invalid(
                API + "/" + self,
                map("operation", "approve", "version", 1, "decision", "Own proposal"),
                "admin",
                403);
        post(
                API + "/" + self,
                map("operation", "reject", "version", 1, "decision", "Needs more detail"),
                reviewManager());
        invalid(
                API + "/" + self,
                map("operation", "retire", "version", 1, "reason", "Unpublished"),
                AUTHOR,
                409);
        review("approve", 1);
        invalid(
                path,
                map("operation", "approve", "version", 1, "decision", "Duplicate"),
                "admin",
                409);
        assertEquals(1, object(get(path, OPERATOR).get("active")).get("version"));

        var submit = launch(1, id());
        var start = new CountDownLatch(1);
        Callable<String> create =
                () -> {
                    start.await();
                    return post(path, submit, OPERATOR).get("change_id").toString();
                };
        String record;
        try (var pool = Executors.newFixedThreadPool(2)) {
            var one = pool.submit(create);
            var two = pool.submit(create);
            start.countDown();
            record = one.get(30, TimeUnit.SECONDS);
            assertEquals(record, two.get(30, TimeUnit.SECONDS));
        }
        invalid(API + "/" + self, submit, OPERATOR, 409);
        invalid(path, launch(2, submit.get("key").toString()), OPERATOR, 409);
        String base = "/api/now/table/change_request/" + record;
        assertEquals("approved", get(base, OPERATOR).get("state"));
        String planning = "/api/openservice/change_request/" + record + "/plan";
        var plan = get(planning, OPERATOR);
        assertEquals(true, plan.get("current"));
        assertEquals(1, object(plan.get("standard_source")).get("version"));
        assertEquals("admin", object(plan.get("standard_source")).get("reviewer"));
        assertEquals(group, get(base, OPERATOR).get("assignment_group"));
        String work = "/api/openservice/records/change_request/" + record + "/work-tasks";
        var waiting = get(work, "admin");
        assertEquals(false, waiting.get("execution_ready"));
        invalid(
                work,
                map(
                        "operation",
                        "claim",
                        "task_id",
                        objects(waiting.get("tasks")).getFirst().get("task_id"),
                        "revision",
                        0,
                        "record_revision",
                        Integer.parseInt(
                                object(waiting.get("parent")).get("sys_mod_count").toString())),
                "admin",
                409);
        nativeState(record, "implement", 200);
        nativeState(record, "closed", 409);
        String tasks = "/api/openservice/records/change_request/" + record + "/work-tasks";
        var queue = get(tasks, "admin");
        var list = objects(queue.get("tasks"));
        assertEquals(2, list.size());
        assertEquals(List.of(list.getFirst().get("task_id")), list.getLast().get("predecessors"));
        int recordRevision =
                Integer.parseInt(object(queue.get("parent")).get("sys_mod_count").toString());
        for (var task : list) {
            var action =
                    map(
                            "operation",
                            "claim",
                            "revision",
                            0,
                            "record_revision",
                            recordRevision,
                            "task_id",
                            task.get("task_id"));
            post(tasks, action, "admin");
            action.putAll(map("operation", "complete", "revision", 1, "outcome", "Verified"));
            post(tasks, action, "admin");
        }
        nativeState(record, "closed", 200);
        var revised = new LinkedHashMap<>(first);
        revised.remove("group_id");
        revised.putAll(
                map(
                        "operation",
                        "revise",
                        "version",
                        1,
                        "title",
                        "Rotate and validate standby",
                        "tasks",
                        "Check alternate host"));
        post(path, revised, AUTHOR);
        assertEquals(1, object(get(path, OPERATOR).get("active")).get("version"));
        review("reject", 2);
        revised.put("version", 2);
        post(path, revised, AUTHOR);
        review("approve", 3);
        invalid(path, launch(1, id()), OPERATOR, 409);
        assertEquals(1, object(get(planning, OPERATOR).get("standard_source")).get("version"));
        var req2 = launch(3, id());
        String next = post(path, req2, OPERATOR).get("change_id").toString();
        assertEquals(
                "Rotate and validate standby",
                get("/api/now/table/change_request/" + next, OPERATOR).get("short_description"));
        Map<String, Object> schema;
        try (var db = h.store.open()) {
            schema = Service.schema(db, "change_request");
        }
        try {
            var custom = new LinkedHashMap<>(schema);
            var brokenFlow = new LinkedHashMap<>(object(schema.get("flow")));
            brokenFlow.put("draft", List.of());
            custom.put("flow", brokenFlow);
            ReferencePickerAcceptance.writeSchema(h, "change_request", custom);
            long records, tasksBefore, receipts;
            try (var db = h.store.open()) {
                records = db.count("SELECT COUNT(*) FROM os_record");
                tasksBefore = db.count("SELECT COUNT(*) FROM os_case_task");
                receipts = db.count("SELECT COUNT(*) FROM os_standard_order");
            }
            var retry = launch(3, id());
            invalid(path, retry, OPERATOR, 409);
            try (var db = h.store.open()) {
                assertEquals(records, db.count("SELECT COUNT(*) FROM os_record"));
                assertEquals(tasksBefore, db.count("SELECT COUNT(*) FROM os_case_task"));
                assertEquals(receipts, db.count("SELECT COUNT(*) FROM os_standard_order"));
            }
            custom.put("flow", schema.get("flow"));
            ReferencePickerAcceptance.writeSchema(h, "change_request", custom);
            String retried = post(path, retry, OPERATOR).get("change_id").toString();
            assertEquals(retried, post(path, retry, OPERATOR).get("change_id"));
            for (var rule : List.of(map("roles", List.of("admin")), map("min_approvals", 1))) {
                custom.put("transition_rules", map("approved", rule));
                ReferencePickerAcceptance.writeSchema(h, "change_request", custom);
                String change = post(path, launch(3, id()), OPERATOR).get("change_id").toString();
                assertEquals(
                        "review",
                        get("/api/now/table/change_request/" + change, OPERATOR).get("state"));
                nativeState(change, "approved", 403);
            }
            custom.remove("transition_rules");
            var flow = new LinkedHashMap<>(object(schema.get("flow")));
            flow.put("review", List.of("rejected"));
            custom.put("flow", flow);
            ReferencePickerAcceptance.writeSchema(h, "change_request", custom);
            String held = post(path, launch(3, id()), OPERATOR).get("change_id").toString();
            assertEquals(
                    "review", get("/api/now/table/change_request/" + held, OPERATOR).get("state"));
            custom.put(
                    "field_rules",
                    map(
                            "implementation_plan",
                            map("type", "string", "read_roles", List.of("admin"))));
            ReferencePickerAcceptance.writeSchema(h, "change_request", custom);
            assertEquals(403, h.get(API, auth(OPERATOR)).statusCode());
        } finally {
            ReferencePickerAcceptance.writeSchema(h, "change_request", schema);
        }
        try (var db = h.store.open()) {
            db.update(
                    "UPDATE os_standard_version SET reviewer_revision=-1 WHERE template_id=? AND"
                        + " version=3",
                    template);
            db.connection.commit();
        }
        invalid(path, launch(3, id()), OPERATOR, 409);
        post(path, map("operation", "retire", "version", 3, "reason", "No longer used"), AUTHOR);
        review("approve", 4);
        assertNull(get(path, OPERATOR).get("active"));
        assertEquals(4, objects(get(path, OPERATOR).get("history")).size());
        assertEquals(next, post(path, req2, OPERATOR).get("change_id"));
        invalid(path, launch(3, id()), OPERATOR, 409);
        invalid(
                path,
                map("operation", "retire", "version", 4, "reason", "Already retired"),
                AUTHOR,
                409);
        try (var db = h.store.open()) {
            for (int i = 0; i < 52; i++) {
                String id = id();
                db.update("INSERT INTO os_standard_template VALUES(?,?,1,0,0)", id, group);
                db.update(
                        "INSERT INTO"
                            + " os_standard_version(template_id,version,kind,status,title,definition,author_id,author,reason,created)"
                            + " SELECT"
                            + " ?,1,kind,status,title,definition,author_id,author,reason,created"
                            + " FROM os_standard_version WHERE template_id=? AND version=1",
                        id,
                        template);
            }
            db.connection.commit();
        }
        var catalog = get(API, OPERATOR);
        assertEquals(50, objects(catalog.get("templates")).size());
        assertEquals(
                4,
                objects(get(API + "?after=" + catalog.get("next"), OPERATOR).get("templates"))
                        .size());
        String owner;
        try (var db = h.store.open()) {
            owner = RecordAccess.owner(db, "admin");
        }
        ProblemInvestigationsAcceptance.access(h, "sys_user_group", group, "private", owner);
        assertTrue(objects(get(API, OPERATOR).get("templates")).isEmpty());
        assertEquals(404, h.get(path, auth(OPERATOR)).statusCode());
    }

    private String reviewManager() throws Exception {
        h.account("StandardReviewer", "admin");
        return "StandardReviewer";
    }
}
