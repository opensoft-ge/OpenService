package ge.opensoft.openservice;

import static ge.opensoft.openservice.Values.*;
import static ge.opensoft.openservice.WorkflowSupport.*;

import static org.junit.jupiter.api.Assertions.*;

import java.net.http.HttpResponse;
import java.util.*;
import java.util.concurrent.*;

final class KnowledgeCorrectionAcceptance {
    private static final String QUEUE = "/api/openservice/knowledge-corrections";
    private static final String ADMIN = "admin",
            EDITOR = "FeedbackEditor",
            READER = "CorrectionReader",
            OTHER = "OtherReader";
    private final WorkflowSupport h;
    private String article, url, feedbackId;

    private KnowledgeCorrectionAcceptance(WorkflowSupport h) {
        this.h = h;
    }

    static void run(WorkflowSupport h) throws Exception {
        new KnowledgeCorrectionAcceptance(h).journey();
    }

    static Map<String, Object> result(HttpResponse<byte[]> r) {
        assertEquals(200, r.statusCode(), html(r));
        return object(parsed(r).get("result"));
    }

    private Map<String, Object> page(String path, String user) throws Exception {
        return result(h.get(path, auth(user)));
    }

    private Map<String, Object> feedback(int v, boolean helpful, String details) throws Exception {
        return result(
                h.json(
                        "POST",
                        url + "/feedback",
                        map("version", v, "helpful", helpful, "details", details),
                        auth(READER)));
    }

    private Map<String, Object> task() throws Exception {
        return objects(page(QUEUE, ADMIN).get("tasks")).getFirst();
    }

    private Map<String, Object> action(String op) throws Exception {
        return map("operation", op, "feedback_id", feedbackId, "revision", task().get("revision"));
    }

    private HttpResponse<byte[]> send(Map<String, Object> body, String user) throws Exception {
        return h.json("POST", QUEUE, body, auth(user));
    }

    private void expect(int code, HttpResponse<byte[]> r) {
        assertEquals(code, r.statusCode(), html(r));
    }

    private void publish() throws Exception {
        String draft = "/api/openservice/knowledge/" + article + "/draft";
        var review = page(draft, ADMIN);
        result(
                h.json(
                        "POST",
                        draft,
                        map(
                                "operation",
                                "publish",
                                "version",
                                review.get("version"),
                                "review",
                                review.get("review"),
                                "confirm",
                                true),
                        auth(ADMIN)));
    }

    private Map<String, Object> ask(String question) throws Exception {
        var request = action("ask");
        request.put("question", question);
        return request;
    }

    private String clarify() throws Exception {
        String question = "Which floor has the temporary desk?";
        var request = ask(question);
        expect(403, send(request, ADMIN));
        expect(400, send(ask(" "), EDITOR));
        result(send(request, EDITOR));
        expect(409, send(request, EDITOR));
        assertEquals("awaiting_reader", task().get("state"));
        assertEquals(
                question, objects(page(url, READER).get("corrections")).getFirst().get("question"));
        assertEquals(0, object(page(url, READER).get("feedback")).get("reviewed"));
        assertTrue(objects(page(url, OTHER).get("corrections")).isEmpty());
        String notice;
        try (var db = h.store.open()) {
            var row =
                    db.one(
                            "SELECT n.notice_id,n.message FROM os_notice n JOIN os_notice_target t"
                                + " ON t.notice_id=n.notice_id WHERE t.kind='knowledge_reply' AND"
                                + " t.target_id=?",
                            feedbackId);
            assertFalse(row.get("message").toString().contains(question));
            notice = "/api/openservice/notifications/" + row.get("notice_id") + "/context";
        }
        expect(404, h.get(notice, auth(OTHER)));
        assertTrue(page(notice, READER).toString().contains(article));
        var reply = action("reply");
        reply.put("answer", "It is on the second floor.");
        expect(404, h.json("POST", url + "/feedback", reply, auth(OTHER)));
        var blank = new LinkedHashMap<>(reply);
        blank.put("answer", "  ");
        expect(400, h.json("POST", url + "/feedback", blank, auth(READER)));
        expect(409, send(ask("A second question"), EDITOR));
        result(send(action("release"), ADMIN));
        expect(409, h.json("POST", url + "/feedback", reply, auth(READER)));
        result(send(action("claim"), EDITOR));
        expect(
                200,
                h.json(
                        "POST",
                        "/api/openservice/me/notifications",
                        map("enabled", false),
                        auth(READER)));
        result(send(ask(question), EDITOR));
        reply.put("revision", task().get("revision"));
        result(h.json("POST", url + "/feedback", reply, auth(READER)));
        expect(409, h.json("POST", url + "/feedback", reply, auth(READER)));
        assertEquals("working", task().get("state"));
        assertEquals(EDITOR, task().get("owner_name"));
        assertEquals(reply.get("answer"), task().get("answer"));
        try (var db = h.store.open()) {
            assertEquals(
                    1,
                    db.count(
                            "SELECT COUNT(*) FROM os_notice_target WHERE kind='knowledge_reply' AND"
                                + " target_id=?",
                            feedbackId));
        }
        return notice;
    }

    private void journey() throws Exception {
        h.account(READER, "requester");
        h.account(OTHER, "reader");
        h.account(EDITOR, "admin");
        try (var db = h.store.open()) {
            String admin = PlatformFoundationTest.bind(db);
            article =
                    KnowledgeSearchAcceptance.article(
                            db, admin, "Printer support", "Use office A.");
            db.connection.commit();
        }
        url = "/api/openservice/knowledge/" + article;
        expect(403, h.get(QUEUE, auth(READER)));
        expect(400, h.get(QUEUE + "?bad=1", auth(ADMIN)));
        expect(400, h.get(QUEUE + "?offset=-1", auth(ADMIN)));
        assertTrue(objects(page(QUEUE, ADMIN).get("tasks")).isEmpty());
        feedback(1, true, "Useful");
        assertTrue(objects(page(QUEUE, ADMIN).get("tasks")).isEmpty());
        var initial = feedback(1, false, "Office A has closed");
        assertEquals("open", objects(initial.get("corrections")).getFirst().get("state"));
        feedbackId = task().get("feedback_id").toString();
        assertEquals(1, task().get("revision"));
        feedback(1, false, "Office A has closed");
        assertEquals(1, task().get("revision"));
        assertEquals(1, page(QUEUE + "?offset=1", ADMIN).get("total"));
        assertTrue(objects(page(QUEUE + "?offset=1", ADMIN).get("tasks")).isEmpty());
        expect(405, h.json("DELETE", QUEUE, map(), auth(ADMIN)));
        expect(403, h.form("/admin/knowledge/corrections", action("claim"), auth(ADMIN)));
        expect(400, send(map("operation", "ignore"), ADMIN));
        expect(400, send(map("operation", "claim"), ADMIN));
        var missing = action("claim");
        missing.put("feedback_id", id());
        expect(404, send(missing, ADMIN));
        expect(409, send(action("release"), ADMIN));
        expect(403, send(action("claim"), READER));
        // Both editors reviewed the same revision. Exactly one can take it.
        var claim = action("claim");
        try (var pool = Executors.newFixedThreadPool(2)) {
            var jobs =
                    List.<Callable<Integer>>of(
                            () -> send(claim, ADMIN).statusCode(),
                            () -> send(claim, EDITOR).statusCode());
            var codes = new ArrayList<Integer>();
            for (var f : pool.invokeAll(jobs)) codes.add(f.get());
            Collections.sort(codes);
            assertEquals(List.of(200, 409), codes);
        }
        String owner = task().get("owner_name").toString(),
                other = owner.equals(ADMIN) ? EDITOR : ADMIN;
        expect(409, send(action("claim"), other));
        var decline = action("decline");
        decline.put("response", "The article is current");
        expect(403, send(decline, other));
        result(send(action("release"), other));
        result(send(action("claim"), EDITOR));
        var stale = action("decline");
        stale.put("response", "Outdated answer");
        feedback(1, false, "Office A moved to B");
        assertEquals("open", task().get("state"));
        expect(409, send(stale, EDITOR));
        feedback(1, true, "Found the temporary route");
        assertTrue(objects(page(QUEUE, ADMIN).get("tasks")).isEmpty());
        assertEquals(
                "withdrawn", objects(page(url, READER).get("corrections")).getFirst().get("state"));
        feedback(1, false, "The article still lists A");
        result(send(action("claim"), EDITOR));
        decline = action("decline");
        decline.put("response", "Use the temporary desk until Monday.");
        result(send(decline, EDITOR));
        assertEquals(1, object(page(url, READER).get("feedback")).get("reviewed"));
        assertEquals(
                "declined", objects(page(url, READER).get("corrections")).getFirst().get("state"));
        assertTrue(objects(page(url, OTHER).get("corrections")).isEmpty());
        expect(409, send(decline, EDITOR));
        feedback(1, false, "B is now permanent");
        result(send(action("claim"), EDITOR));
        String clarificationNotice = clarify();
        var fix = action("address");
        fix.putAll(map("response", "We published the new office.", "version", 1));
        expect(409, send(fix, EDITOR));
        publish();
        fix.put("version", 2);
        expect(409, send(fix, EDITOR));
        assertEquals(0, task().get("correction_version"));
        result(
                h.json(
                        "PATCH",
                        "/api/now/table/kb_knowledge/" + article,
                        map("text", "Use office B."),
                        auth(ADMIN)));
        assertEquals("Use office A.", object(page(url, READER).get("article")).get("content"));
        publish();
        assertEquals(3, task().get("correction_version"));
        expect(409, send(fix, EDITOR));
        result(
                h.json(
                        "POST",
                        "/api/openservice/knowledge-feedback/" + article,
                        map(
                                "feedback_id",
                                feedbackId,
                                "revision",
                                objectFeedbackRevision(),
                                "note",
                                "Private editorial discussion"),
                        auth(ADMIN)));
        fix.put("version", 3);
        result(send(fix, EDITOR));
        expect(409, send(fix, EDITOR));
        var receipt = page(url, READER);
        assertNull(receipt.get("feedback"));
        var outcome = objects(receipt.get("corrections")).getFirst();
        assertEquals("addressed", outcome.get("state"));
        assertEquals(1, outcome.get("source_version"));
        assertEquals(3, outcome.get("fixed_version"));
        assertEquals("We published the new office.", outcome.get("response"));
        assertFalse(receipt.toString().contains("Private editorial discussion"));
        assertTrue(objects(page(url, OTHER).get("corrections")).isEmpty());
        assertTrue(objects(page(QUEUE, ADMIN).get("tasks")).isEmpty());
        var accept =
                map(
                        "operation",
                        "accept_correction",
                        "feedback_id",
                        feedbackId,
                        "revision",
                        outcome.get("revision"));
        expect(404, h.json("POST", url + "/feedback", accept, auth(OTHER)));
        var invalid = new LinkedHashMap<>(accept);
        invalid.put("operation", "other");
        expect(400, h.json("POST", url + "/feedback", invalid, auth(READER)));
        invalid.put("operation", "accept_correction");
        invalid.put("reason", "extra");
        expect(400, h.json("POST", url + "/feedback", invalid, auth(READER)));
        publish();
        expect(409, h.json("POST", url + "/feedback", accept, auth(READER)));
        var reopen = new LinkedHashMap<>(accept);
        reopen.put("operation", "reopen_correction");
        expect(400, h.json("POST", url + "/feedback", reopen, auth(READER)));
        reopen.put("reason", "Please specify the floor.");
        result(h.json("POST", url + "/feedback", reopen, auth(READER)));
        expect(409, h.json("POST", url + "/feedback", reopen, auth(READER)));
        accept.put("revision", task().get("revision"));
        expect(409, h.json("POST", url + "/feedback", accept, auth(READER)));
        assertEquals("Please specify the floor.", task().get("reader_note"));
        assertEquals(3, task().get("rejected_version"));
        assertEquals(0, task().get("correction_version"));
        result(send(action("claim"), EDITOR));
        String editorId = task().get("owner_id").toString();
        var release = action("release");
        expect(
                200,
                h.json(
                        "PATCH",
                        "/api/openservice/users/" + editorId + "/role",
                        map("role", "agent"),
                        auth(ADMIN)));
        expect(403, send(release, EDITOR));
        result(send(release, ADMIN));
        result(send(action("claim"), ADMIN));
        result(
                h.json(
                        "PATCH",
                        "/api/now/table/kb_knowledge/" + article,
                        map("short_description", "Printer support on floor two"),
                        auth(ADMIN)));
        publish();
        assertEquals(5, task().get("correction_version"));
        var revised = action("address");
        revised.putAll(map("response", "The title now lists the floor.", "version", 5));
        result(send(revised, ADMIN));
        accept.put(
                "revision",
                objects(page(url, READER).get("corrections")).getFirst().get("revision"));
        var confirmed = result(h.json("POST", url + "/feedback", accept, auth(READER)));
        assertEquals("accepted", objects(confirmed.get("corrections")).getFirst().get("state"));
        expect(409, h.json("POST", url + "/feedback", accept, auth(READER)));
        expect(400, h.get(url + "?correction_offset=-1", auth(READER)));
        // One correction per historical publication stays available to its author.
        for (int v = 5; v <= 24; v++) {
            if (v > 5) publish();
            feedback(v, false, "Follow-up on version " + v);
        }
        var recent = page(url, READER);
        assertEquals(true, recent.get("more_corrections"));
        assertEquals(20, objects(recent.get("corrections")).size());
        assertEquals(
                "/knowledge/" + article + "?correction_offset=20#feedback-" + feedbackId,
                page(clarificationNotice, READER).get("url"));
        var older = page(url + "?correction_offset=20", READER);
        assertEquals(false, older.get("more_corrections"));
        assertEquals("accepted", objects(older.get("corrections")).getFirst().get("state"));
        assertTrue(
                html(h.get("/knowledge/" + article + "?correction_offset=20", auth(READER)))
                        .contains("Newer corrections"));
        assertTrue(
                objects(page(url + "?correction_offset=20", OTHER).get("corrections")).isEmpty());
        String originalFeedback = feedbackId;
        feedbackId = task().get("feedback_id").toString();
        result(send(action("claim"), ADMIN));
        result(send(ask("Does the earlier report still apply?"), ADMIN));
        var olderReply = action("reply");
        olderReply.put("answer", "The same desk is affected.");
        publish();
        feedback(25, false, "Separate feedback for today");
        var answeredPage = result(h.json("POST", url + "/feedback", olderReply, auth(READER)));
        assertEquals(20, answeredPage.get("correction_offset"));
        assertEquals(
                feedbackId, objects(answeredPage.get("corrections")).getFirst().get("feedback_id"));
        try (var db = h.store.open()) {
            assertEquals(
                    1,
                    db.count(
                            "SELECT COUNT(*) FROM os_security_event WHERE"
                                    + " action='knowledge.correction_accepted'"));
            assertEquals(
                    1,
                    db.count(
                            "SELECT COUNT(*) FROM os_security_event WHERE"
                                    + " action='knowledge.correction_reopened'"));
            String admin = PlatformFoundationTest.bind(db);
            RecordAccess.change(
                    db,
                    Service.record(db, "kb_knowledge", article),
                    admin,
                    map("visibility", "private", "owner_id", admin));
            db.connection.commit();
        }
        expect(404, h.get(url, auth(READER)));
        expect(404, h.json("POST", url + "/feedback", accept, auth(READER)));
        expect(404, h.get(clarificationNotice, auth(READER)));
        expect(409, send(ask("Can you still see this article?"), ADMIN));
        assertEquals(0, task().get("published_available"));
        try (var db = h.store.open()) {
            db.update("DELETE FROM os_knowledge_feedback WHERE feedback_id=?", originalFeedback);
            db.connection.commit();
        }
        expect(404, h.get(clarificationNotice, auth(READER)));
    }

    private int objectFeedbackRevision() throws Exception {
        return (int)
                objects(page("/api/openservice/knowledge-feedback/" + article, ADMIN).get("rows"))
                        .getFirst()
                        .get("revision");
    }
}
