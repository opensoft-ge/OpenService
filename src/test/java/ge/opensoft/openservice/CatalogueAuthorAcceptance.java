package ge.opensoft.openservice;

import static ge.opensoft.openservice.Values.*;
import static ge.opensoft.openservice.WorkflowSupport.*;

import static org.junit.jupiter.api.Assertions.*;

import java.net.http.HttpResponse;
import java.util.*;
import java.util.concurrent.*;

final class CatalogueAuthorAcceptance {
    private static final String ADMIN = "admin",
            AUTHOR = "OfferingAuthor",
            PEER = "OfferingColleague",
            STAFF = "OfferingStaff";
    private static final String API = "/api/openservice/catalogue", ASSIGNED = API + "-authoring";
    private final WorkflowSupport h;
    private String item, policy, desk, release, group;

    private CatalogueAuthorAcceptance(WorkflowSupport h) {
        this.h = h;
    }

    static void run(WorkflowSupport h) throws Exception {
        new CatalogueAuthorAcceptance(h).journey();
    }

    private void status(int code, HttpResponse<byte[]> response) {
        assertEquals(code, response.statusCode(), html(response));
    }

    private Map<String, Object> get(String path, String user) throws Exception {
        var r = h.get(path, auth(user));
        status(200, r);
        return object(parsed(r).get("result"));
    }

    private HttpResponse<byte[]> post(String path, Map<String, Object> body, String user)
            throws Exception {
        return h.json("POST", path, body, auth(user));
    }

    private void command(int expected, String path, Map<String, Object> body, String user)
            throws Exception {
        status(expected, post(path, body, user));
    }

    private void assign(String groupId, String scope) throws Exception {
        command(
                200,
                policy,
                map(
                        "revision",
                        object(get(policy, ADMIN).get("grant")).get("revision"),
                        "group_id",
                        groupId,
                        "scope",
                        scope),
                ADMIN);
    }

    private void membership(String name, boolean add) throws Exception {
        String user = KnowledgeReviewsAcceptance.accountId(h.store, name);
        String path = "/api/openservice/groups/" + group + "/members";
        var r =
                add
                        ? h.json("PUT", path, map("user_id", user), auth(ADMIN))
                        : h.json("DELETE", path + "/" + user, map(), auth(ADMIN));
        assertTrue(r.statusCode() >= 200 && r.statusCode() < 300, html(r));
    }

    private Map<String, Object> message(String op, String who) throws Exception {
        var v = get(desk, who);
        var live = object(v.get("live"));
        var result =
                map(
                        "operation",
                        op,
                        "authority_revision",
                        live.get("authority_revision"),
                        "revision",
                        live.get("revision"));
        if (!op.equals("checkout") && v.get("working") != null) {
            var d = object(v.get("working"));
            result.putAll(map("draft_id", d.get("offering_id"), "revision", d.get("revision")));
        }
        return result;
    }

    private void edit(String op, Map<String, Object> extra, int code) throws Exception {
        var m = message(op, AUTHOR);
        m.putAll(extra);
        command(code, desk, m, AUTHOR);
    }

    private Map<String, Object> review(String op) throws Exception {
        var copy = object(get(release, ADMIN).get("working"));
        return map(
                "operation",
                op,
                "draft_id",
                copy.get("offering_id"),
                "revision",
                copy.get("revision"),
                "reason",
                "Publisher decision");
    }

    private List<Map<String, Object>> assigned(String who) throws Exception {
        var r = h.get(ASSIGNED, auth(who));
        status(200, r);
        return objects(parsed(r).get("result"));
    }

    private void journey() throws Exception {
        h.account(AUTHOR, "requester");
        h.account(PEER, "requester");
        h.account(STAFF, "agent");
        group = DashboardsAcceptance.group(h.store, "Catalog editors", AUTHOR);
        membership(STAFF, true);
        var creation = post(API, CatalogueAcceptance.offering("Loan laptop", 0, true), ADMIN);
        status(201, creation);
        item = object(parsed(creation).get("result")).get("offering_id").toString();
        policy = API + "/" + item + "/authors";
        release = API + "/" + item + "/release";
        desk = ASSIGNED + "/" + item;
        assertTrue(assigned(AUTHOR).isEmpty());
        status(404, h.get(desk, auth(AUTHOR)));
        status(403, h.get(policy, auth(AUTHOR)));
        status(404, h.get(API + "/" + id() + "/authors", auth(ADMIN)));
        command(400, policy, map(), ADMIN);
        command(400, policy, map("revision", 0, "scope", "all", "group_id", ""), ADMIN);
        command(400, policy, map("revision", 0, "scope", "description", "group_id", 12), ADMIN);
        assign(group, "description");
        assign(group, "description");
        assertEquals(1, object(get(policy, ADMIN).get("grant")).get("revision"));
        assertEquals(
                List.of(item), assigned(AUTHOR).stream().map(r -> r.get("offering_id")).toList());
        assertTrue(assigned(PEER).isEmpty());
        status(404, h.get(desk, auth(PEER)));
        assertFalse(get(desk, AUTHOR).toString().contains("fulfilment_group_id"));
        var unrelated =
                post(API, CatalogueAcceptance.offering("Separate offering", 0, true), ADMIN);
        String other = object(parsed(unrelated).get("result")).get("offering_id").toString();
        status(404, h.get(ASSIGNED + "/" + other, auth(AUTHOR)));
        command(404, ASSIGNED + "/" + other, message("checkout", AUTHOR), AUTHOR);
        var checkout = message("checkout", AUTHOR);
        var bad = new LinkedHashMap<>(checkout);
        bad.put("active", true);
        command(400, desk, bad, AUTHOR);
        // Both group members can author the offering, but only one checkout can win.
        try (var pool = Executors.newFixedThreadPool(2)) {
            var tasks =
                    List.<Callable<Integer>>of(
                            () -> post(desk, checkout, AUTHOR).statusCode(),
                            () -> post(desk, checkout, STAFF).statusCode());
            var codes = new ArrayList<Integer>();
            for (var p : pool.invokeAll(tasks)) codes.add(p.get());
            Collections.sort(codes);
            assertEquals(List.of(200, 409), codes);
        }
        if (get(desk, AUTHOR).get("working") == null) {
            command(200, release, review("discard"), ADMIN);
            edit("checkout", map(), 200);
        }
        command(409, desk, message("checkout", STAFF), STAFF);
        assertNull(get(desk, STAFF).get("working"));
        command(409, desk, message("save", STAFF), STAFF);
        edit("submit", map("reason", "Nothing changed"), 400);
        edit("save", map("description", "Incomplete", "name", "Change name"), 400);
        edit("publish", map(), 400);
        edit("save", map("description", "Deliver a laptop to your office."), 200);
        assertFalse(get(API + "/" + item, PEER).toString().contains("Deliver a laptop"));
        var wrong = message("submit", AUTHOR);
        wrong.put("draft_id", id());
        command(409, desk, wrong, AUTHOR);
        edit("submit", map("scope", "all"), 400);
        edit("withdraw", map("reason", "Too soon"), 409);
        edit("submit", map("reason", "New delivery instructions"), 200);
        edit("save", map("description", "Overwrite"), 409);
        edit("withdraw", map("reason", "One more edit"), 200);
        edit("submit", map("reason", "Ready for publication"), 200);
        command(403, release, review("publish"), AUTHOR);
        command(200, release, review("return"), ADMIN);
        assertEquals("return", object(get(desk, AUTHOR).get("decision")).get("operation"));
        edit("save", map("description", "Allow two days for delivery."), 200);
        assertEquals("Publisher decision", object(get(desk, AUTHOR).get("decision")).get("reason"));
        edit("submit", map("reason", "Updated after review"), 200);
        var decision = review("publish");
        membership(AUTHOR, false);
        status(404, h.get(desk, auth(AUTHOR)));
        command(409, release, decision, ADMIN);
        membership(AUTHOR, true);
        assign(group, "name_description");
        assertNull(get(desk, AUTHOR).get("working"));
        command(409, release, decision, ADMIN);
        command(200, release, review("discard"), ADMIN);
        command(409, desk, checkout, AUTHOR);
        edit("checkout", map(), 200);
        edit("save", map("name", "Remote laptop", "description", "Delivered to your home"), 200);
        edit("submit", map("reason", "Enable home delivery"), 200);
        decision = review("publish");
        command(200, release, decision, ADMIN);
        command(409, release, decision, ADMIN);
        assertEquals("Remote laptop", get(API + "/" + item, PEER).get("name"));
        assertEquals("publish", object(get(desk, AUTHOR).get("decision")).get("operation"));
        assertEquals(
                0,
                objects(get(release, ADMIN).get("history")).stream()
                        .filter(
                                r ->
                                        "publish".equals(r.get("operation"))
                                                && !ADMIN.equals(r.get("actor_name")))
                        .count());
        var live = get(API + "/" + item, PEER);
        status(
                201,
                post(
                        API + "/" + item + "/order",
                        map("revision", live.get("revision"), "details", "For Monday", "key", id()),
                        PEER));
        assign("", "description");
        assertTrue(assigned(AUTHOR).isEmpty());
        status(404, h.get(desk, auth(AUTHOR)));
    }
}
