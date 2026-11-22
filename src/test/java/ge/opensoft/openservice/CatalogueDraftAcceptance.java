package ge.opensoft.openservice;

import static ge.opensoft.openservice.Values.*;
import static ge.opensoft.openservice.WorkflowSupport.*;

import static org.junit.jupiter.api.Assertions.*;

import java.util.*;
import java.util.concurrent.*;

final class CatalogueDraftAcceptance {
    static final String API = "/api/openservice/catalogue";
    private static final String AUTHOR = "admin",
            REVIEWER = "ReleaseReviewer",
            BUYER = "ReleaseBuyer";
    private final WorkflowSupport h;
    private String live, path;

    private CatalogueDraftAcceptance(WorkflowSupport h) {
        this.h = h;
    }

    static void run(WorkflowSupport h) throws Exception {
        new CatalogueDraftAcceptance(h).run();
    }

    private Map<String, Object> get(String url, String user) throws Exception {
        return TransferAcceptance.result(h.get(url, auth(user)), 200);
    }

    private Map<String, Object> write(
            String method, String url, Map<String, Object> body, String user, int expected)
            throws Exception {
        var r = h.json(method, url, body, auth(user));
        assertEquals(expected, r.statusCode(), html(r));
        return expected < 300 ? object(parsed(r).get("result")) : Map.of();
    }

    private Map<String, Object> state() throws Exception {
        return get(path, AUTHOR);
    }

    private Map<String, Object> message(String operation) throws Exception {
        var v = state();
        if (operation.equals("checkout"))
            return map("operation", operation, "revision", object(v.get("live")).get("revision"));
        var copy = object(v.get("working"));
        var result =
                map(
                        "operation",
                        operation,
                        "draft_id",
                        copy.get("offering_id"),
                        "revision",
                        copy.get("revision"));
        if (!operation.equals("preview")) result.put("reason", "Reviewed against desk procedures");
        return result;
    }

    private Map<String, Object> action(String operation, String actor, int status)
            throws Exception {
        return write("POST", path, message(operation), actor, status);
    }

    private String order(String user, String key, int rev, Map<String, Object> answers, int status)
            throws Exception {
        var result =
                write(
                        "POST",
                        API + "/" + live + "/order",
                        map(
                                "revision",
                                rev,
                                "key",
                                key,
                                "details",
                                "Desk delivery",
                                "answers",
                                answers),
                        user,
                        status);
        return Objects.toString(result.get("sys_id"), "");
    }

    private void run() throws Exception {
        h.account(REVIEWER, "admin");
        h.account("AlternateReviewer", "admin");
        h.account(BUYER, "requester");
        h.account("FormerAudience", "requester");
        String first = h.add("sys_user_group").get("sys_id").toString(),
                second = h.add("sys_user_group").get("sys_id").toString();
        FulfilmentAcceptance.member(h, second, BUYER, true);
        live =
                write(
                                "POST",
                                API,
                                CatalogueAcceptance.offering("Desk delivery", 0, true),
                                AUTHOR,
                                201)
                        .get("offering_id")
                        .toString();
        String url = API + "/" + live;
        path = url + "/release";
        assertEquals(403, h.get(path, auth(BUYER)).statusCode());
        assertNull(state().get("working"));
        assertEquals(400, h.get(path + "?archived=true", auth(AUTHOR)).statusCode());
        String originalStep =
                CatalogueWorkflowsAcceptance.add(h, live, first, "Pack the original kit");
        CatalogueWorkflowsAcceptance.send(
                h, live, CatalogueWorkflowsAcceptance.command(h, live, "enable"));
        int base = ((Number) get(url, BUYER).get("revision")).intValue();
        var checkout = message("checkout");
        write(
                "POST",
                path,
                map("operation", "checkout", "revision", base, "draft_id", id()),
                AUTHOR,
                400);
        action("checkout", AUTHOR, 200);
        write("POST", path, checkout, REVIEWER, 409);
        String copy = object(state().get("working")).get("offering_id").toString(),
                copyUrl = API + "/" + copy;
        assertEquals(404, h.get(copyUrl, auth(BUYER)).statusCode());
        var available = objects(parsed(h.get(API, auth(BUYER))).get("result"));
        assertEquals(List.of(live), available.stream().map(i -> i.get("offering_id")).toList());
        try (var db = h.store.open()) {
            ApprovalTest.as(db, "admin");
            assertEquals(
                    List.of(live),
                    Catalogue.list(db, true).stream().map(i -> i.get("offering_id")).toList());
        }
        assertEquals(404, h.get(copyUrl + "/release", auth(AUTHOR)).statusCode());
        assertEquals(
                404,
                h.json(
                                "POST",
                                copyUrl + "/order",
                                map("revision", 1, "key", id(), "details", ""),
                                auth(AUTHOR))
                        .statusCode());
        write("PUT", url, CatalogueAcceptance.offering("Premature", base, true), AUTHOR, 409);
        write("PUT", copyUrl, CatalogueAcceptance.offering("Other admin", 1, false), REVIEWER, 403);
        write("PUT", copyUrl, CatalogueAcceptance.offering("Premature", 1, true), AUTHOR, 400);
        write(
                "PUT",
                copyUrl,
                CatalogueAcceptance.offering("Priority kit delivery", 1, false),
                AUTHOR,
                200);
        var oldKey = id();
        String original = order("FormerAudience", oldKey, base, map(), 201);
        var q =
                map(
                        "key",
                        "office",
                        "label",
                        "Receiving office",
                        "type",
                        "choice",
                        "required",
                        true,
                        "choices",
                        List.of("East", "West"));
        write(
                "PUT",
                copyUrl + "/questions",
                map("revision", 2, "questions", List.of(q)),
                AUTHOR,
                200);
        write("PUT", copyUrl + "/eligibility", map("revision", 3, "group_id", second), AUTHOR, 200);
        write("PUT", copyUrl + "/routing", map("revision", 4, "group_id", second), AUTHOR, 200);
        var edit = CatalogueWorkflowsAcceptance.command(h, copy, "edit");
        edit.putAll(
                map(
                        "step_id",
                        originalStep,
                        "summary",
                        "Prepare priority kit",
                        "details",
                        "Apply the new checklist",
                        "group_id",
                        second));
        CatalogueWorkflowsAcceptance.send(h, copy, edit);
        CatalogueWorkflowsAcceptance.add(h, copy, second, "Verify receipt");
        assertEquals("Desk delivery", get(url, BUYER).get("name"));
        assertEquals(
                1, objects(CatalogueWorkflowsAcceptance.tasks(h, original).get("tasks")).size());
        assertEquals(
                first,
                objects(CatalogueWorkflowsAcceptance.tasks(h, original).get("tasks"))
                        .getFirst()
                        .get("group_id"));
        var preview = message("preview");
        write("POST", path, preview, AUTHOR, 400);
        preview.put("answers", map("office", "East"));
        assertEquals(
                "East",
                objects(write("POST", path, preview, REVIEWER, 200).get("preview"))
                        .getFirst()
                        .get("value"));
        try (var db = h.store.open()) {
            assertEquals(1, db.count("SELECT COUNT(*) FROM os_catalog_order"));
            assertEquals(
                    1, db.count("SELECT COUNT(*) FROM os_case_task WHERE parent_id=?", original));
        }
        preview.put("order", true);
        write("POST", path, preview, AUTHOR, 400);
        var bad = message("submit");
        bad.remove("reason");
        write("POST", path, bad, AUTHOR, 400);
        bad = message("submit");
        bad.put("draft_id", id());
        write("POST", path, bad, AUTHOR, 409);
        action("unknown", AUTHOR, 400);
        action("withdraw", AUTHOR, 409);
        action("publish", REVIEWER, 409);
        action("submit", REVIEWER, 403);
        var submitted = message("submit");
        write("POST", path, submitted, AUTHOR, 200);
        write("POST", path, submitted, AUTHOR, 409);
        action("submit", AUTHOR, 409);
        write(
                "PUT",
                copyUrl + "/questions",
                map(
                        "revision",
                        object(state().get("working")).get("revision"),
                        "questions",
                        List.of()),
                AUTHOR,
                409);
        action("publish", AUTHOR, 403);
        action("return", REVIEWER, 200);
        action("submit", AUTHOR, 200);
        action("withdraw", AUTHOR, 200);
        action("submit", AUTHOR, 200);
        new Store(h.environment);
        var publish = message("publish");
        var start = new CountDownLatch(1);
        java.util.function.Function<String, Callable<Integer>> decide =
                reviewer ->
                        () -> {
                            start.await();
                            return h.json("POST", path, publish, auth(reviewer)).statusCode();
                        };
        try (var pool = Executors.newFixedThreadPool(2)) {
            var a = pool.submit(decide.apply(REVIEWER));
            var b = pool.submit(decide.apply("AlternateReviewer"));
            start.countDown();
            assertEquals(
                    List.of(200, 409),
                    java.util.stream.Stream.of(
                                    a.get(30, TimeUnit.SECONDS), b.get(30, TimeUnit.SECONDS))
                            .sorted()
                            .toList());
        }
        var history = objects(state().get("history"));
        assertEquals(1, history.stream().filter(e -> "publish".equals(e.get("operation"))).count());
        assertTrue(
                Set.of(REVIEWER, "AlternateReviewer")
                        .contains(history.getFirst().get("actor_name")));
        assertNull(state().get("working"));
        assertEquals("Priority kit delivery", get(url, BUYER).get("name"));
        assertEquals(404, h.get(url, auth("FormerAudience")).statusCode());
        order(BUYER, id(), base, map("office", "West"), 409);
        order(BUYER, id(), base + 1, map(), 400);
        String newer = order(BUYER, id(), base + 1, map("office", "West"), 201);
        var newTasks = objects(CatalogueWorkflowsAcceptance.tasks(h, newer).get("tasks"));
        assertEquals(
                List.of("Prepare priority kit", "Verify receipt"),
                newTasks.stream().map(r -> r.get("summary")).toList());
        for (var row : newTasks) {
            assertEquals(second, row.get("group_id"));
            String task = row.get("task_id").toString();
            var claim = CatalogueWorkflowsAcceptance.taskBody(h, newer, task, "claim");
            write("POST", CatalogueWorkflowsAcceptance.tasksApi(newer), claim, AUTHOR, 200);
            var finish = CatalogueWorkflowsAcceptance.taskBody(h, newer, task, "complete");
            finish.put("outcome", "Delivered and verified");
            write("POST", CatalogueWorkflowsAcceptance.tasksApi(newer), finish, AUTHOR, 200);
        }
        assertEquals("complete", get("/api/now/table/sc_request/" + newer, BUYER).get("state"));
        assertTrue(
                get("/api/now/table/sc_request/" + newer, BUYER)
                        .get("description")
                        .toString()
                        .contains("West"));
        assertEquals(original, order("FormerAudience", oldKey, base, map(), 201));
        assertEquals(
                "Desk delivery",
                get("/api/now/table/sc_request/" + original, "FormerAudience")
                        .get("short_description"));
        assertEquals(
                "Pack the original kit",
                objects(CatalogueWorkflowsAcceptance.tasks(h, original).get("tasks"))
                        .getFirst()
                        .get("summary"));
        action("checkout", AUTHOR, 200);
        var discard = message("discard");
        action("discard", REVIEWER, 200);
        action("checkout", AUTHOR, 200);
        write("POST", path, discard, AUTHOR, 409);
        action("discard", AUTHOR, 200);
        assertNull(state().get("checkout"));
        // Recheck the proposed audience when a reviewer decides, even after a successful
        // submission.
        action("checkout", AUTHOR, 200);
        var checked = object(state().get("working"));
        String retiringGroup = h.add("sys_user_group").get("sys_id").toString();
        write(
                "PUT",
                API + "/" + checked.get("offering_id") + "/eligibility",
                map("group_id", retiringGroup, "revision", checked.get("revision")),
                AUTHOR,
                200);
        action("submit", AUTHOR, 200);
        var deleted =
                h.json(
                        "DELETE",
                        "/api/now/table/sys_user_group/" + retiringGroup,
                        null,
                        auth(AUTHOR));
        assertEquals(204, deleted.statusCode(), html(deleted));
        action("publish", REVIEWER, 404);
        assertEquals(base + 1, get(url, BUYER).get("revision"));
        assertEquals("review", object(state().get("checkout")).get("state"));
        action("return", REVIEWER, 200);
        action("discard", AUTHOR, 200);
    }
}
