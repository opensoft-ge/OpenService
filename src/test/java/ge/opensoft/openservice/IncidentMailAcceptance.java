package ge.opensoft.openservice;

import static ge.opensoft.openservice.Values.*;
import static ge.opensoft.openservice.WorkflowSupport.*;
import static ge.opensoft.openservice.EmployeeCasesAcceptance.result;
import static org.junit.jupiter.api.Assertions.*;

import java.util.*;
import java.util.regex.Pattern;

/** Desk question and resolution emails answered through the trusted inbound mailbox. */
final class IncidentMailAcceptance {
    static final String PREFS = "/api/openservice/reported-incidents/email", REPORTS = "/api/openservice/reported-incidents";
    private final WorkflowSupport h;
    private String[] ids;

    private IncidentMailAcceptance(WorkflowSupport h) {
        this.h = h;
    }

    static void run(WorkflowSupport h) throws Exception {
        new IncidentMailAcceptance(h).journey();
    }

    static void eligibility(WorkflowSupport h) throws Exception {
        new IncidentMailAcceptance(h).boundaries();
    }

    static void fullQueue(WorkflowSupport h) throws Exception {
        new IncidentMailAcceptance(h).queueFull();
    }

    static void concurrentQueue(WorkflowSupport h) throws Exception {
        new IncidentMailAcceptance(h).overlap();
    }

    static void receiptLinks(WorkflowSupport h) throws Exception {
        new IncidentMailAcceptance(h).links();
    }

    static void resolutionChoices(WorkflowSupport h) throws Exception {
        new IncidentMailAcceptance(h).choices();
    }

    /** The resolution email offers only the decisions the employee's receipt offers. */
    private void choices() throws Exception {
        setup();
        enable(true);
        Map<String, Object> original;
        try (var db = h.store.open()) {
            original = Service.schema(db, "incident");
        }
        try {
            for (String denied : List.of("2", "7")) {
                String id = report();
                state(id, "2");
                var schema = new LinkedHashMap<>(original);
                schema.put("transition_rules", map(denied, map("roles", List.of("admin"))));
                ReferencePickerAcceptance.writeSchema(h, "incident", schema);
                state(id, "6");
                var page = receipt(id);
                assertEquals(!denied.equals("2"), page.get("can_reopen"));
                assertEquals(!denied.equals("7"), page.get("can_accept"));
                String message = deliver();
                assertNotNull(message);
                String flat = message.replaceAll("=\\r?\\n", "").replaceAll("\\s+", " ");
                assertEquals(!denied.equals("2"), flat.contains("Please reopen"), "Reopen instruction when can_reopen=" + page.get("can_reopen") + ": " + message);
                assertEquals(!denied.equals("7"), flat.contains("To accept the resolution"), "Accept instruction when can_accept=" + page.get("can_accept") + ": " + message);
                ReferencePickerAcceptance.writeSchema(h, "incident", original);
            }
        } finally {
            ReferencePickerAcceptance.writeSchema(h, "incident", original);
        }
    }

    static void legacyResolution(WorkflowSupport h) throws Exception {
        new IncidentMailAcceptance(h).legacy();
    }

    static void waitingNeedsReply(WorkflowSupport h) throws Exception {
        new IncidentMailAcceptance(h).waitingPanel();
    }

    /** F9: the receipt asks for a reply only while the reporter can post one. */
    private void waitingPanel() throws Exception {
        setup();
        String id = report();
        ask(id);
        var waiting = object(receipt(id).get("caller_response"));
        assertEquals(true, receipt(id).get("can_reply"));
        assertEquals(List.of("attempts", "max_attempts", "next_check"), new ArrayList<>(waiting.keySet()));
        assertEquals(2, ((Number) waiting.get("max_attempts")).intValue());
        assertTrue(html(h.get("/reported-incidents/" + id, auth("MailSender"))).contains("The desk needs your reply"));
        Map<String, Object> original;
        try (var db = h.store.open()) {
            original = Service.schema(db, "incident");
        }
        var restricted = new LinkedHashMap<>(original);
        restricted.put("field_rules", map("comments", map("type", "string", "read_roles", List.of("admin", "agent", "requester"), "write_roles", List.of("admin", "agent"))));
        ReferencePickerAcceptance.writeSchema(h, "incident", restricted);
        try {
            var page = receipt(id);
            assertEquals(true, page.get("comments_allowed"));
            assertEquals(false, page.get("can_reply"));
            assertNull(page.get("caller_response"), "Receipt asks for a reply although can_reply is false: " + page.get("caller_response"));
            String view = html(h.get("/reported-incidents/" + id, auth("MailSender")));
            assertFalse(view.contains("The desk needs your reply"), "HTML receipt asks for a reply although can_reply is false");
        } finally {
            ReferencePickerAcceptance.writeSchema(h, "incident", original);
        }
    }

    static void questionWithoutReply(WorkflowSupport h) throws Exception {
        new IncidentMailAcceptance(h).noReply();
    }

    /** Queue the pending resolution and rewrite its job to the payload shape queued before can_accept/can_reopen existed. */
    private String queueLegacy() throws Exception {
        String job;
        try (var db = h.store.open()) {
            IncidentMail.queue(h.store, db, System.currentTimeMillis());
            db.connection.commit();
            job = db.one("SELECT job_id FROM os_incident_mail WHERE state='queued' ORDER BY created_at DESC,mail_id DESC LIMIT 1").get("job_id").toString();
        }
        var payload = payload(job);
        payload.remove("can_accept");
        payload.remove("can_reopen");
        sql("UPDATE os_outbox SET envelope=? WHERE job_id=?", Outbox.encrypt(h.store.secret, JSON.writeValueAsString(payload)), job);
        return job;
    }

    /** F7: a resolution job queued before the decision keys existed still delivers while the receipt offers both decisions. */
    private void legacy() throws Exception {
        setup();
        enable(true);
        String id = report();
        state(id, "2");
        state(id, "6");
        assertEquals(true, receipt(id).get("can_accept"));
        assertEquals(true, receipt(id).get("can_reopen"));
        String job = queueLegacy();
        String message = deliver();
        assertNotNull(message, "A legacy resolution job must be delivered while the receipt offers both decisions; job state " + job(job).get("state"));
        String flat = message.replaceAll("=\\r?\\n", "").replaceAll("\\s+", " ");
        assertTrue(flat.contains("Please reopen"), message);
        assertTrue(flat.contains("To accept the resolution"), message);

        // A legacy job whose receipt now withholds a decision is still cancelled.
        Map<String, Object> original;
        try (var db = h.store.open()) {
            original = Service.schema(db, "incident");
        }
        try {
            String other = report();
            state(other, "2");
            var schema = new LinkedHashMap<>(original);
            schema.put("transition_rules", map("2", map("roles", List.of("admin"))));
            ReferencePickerAcceptance.writeSchema(h, "incident", schema);
            state(other, "6");
            assertEquals(false, receipt(other).get("can_reopen"));
            String withheld = queueLegacy();
            assertNull(deliver());
            assertEquals("cancelled", job(withheld).get("state"));
        } finally {
            ReferencePickerAcceptance.writeSchema(h, "incident", original);
        }
    }

    /** F8: a question email must not invite an email answer the employee's receipt does not allow. */
    private void noReply() throws Exception {
        setup();
        enable(true);
        String id = report();
        // CallerInformation.ask refuses while the reporter cannot write comments, so the restriction follows the question.
        ask(id);
        Map<String, Object> original;
        try (var db = h.store.open()) {
            original = Service.schema(db, "incident");
        }
        var restricted = new LinkedHashMap<>(original);
        restricted.put("field_rules", map("comments", map("type", "string", "write_roles", List.of("admin", "agent"))));
        ReferencePickerAcceptance.writeSchema(h, "incident", restricted);
        try {
            assertEquals(false, receipt(id).get("can_reply"));
            String message = deliver();
            if (message == null) return;
            var refused = h.json("POST", InboundMailAcceptance.api(ids[0]), mail("answer-1", thread(message), "Re: Information requested", "The west gateway"), "Bearer " + ids[1]);
            assertEquals(403, refused.statusCode(), html(refused));
            assertTrue(html(refused).contains("Public comments are restricted"), html(refused));
            String flat = message.replaceAll("=\\r?\\n", "").replaceAll("\\s+", " ");
            assertFalse(flat.contains("Reply to this email to answer"), "Question email invites a reply although can_reply is false: " + message);
        } finally {
            ReferencePickerAcceptance.writeSchema(h, "incident", original);
        }
    }

    private void setup() throws Exception {
        ids = InboundMailAcceptance.setup(h);
        assertEquals(302, h.protectedForm("/admin/starter-desk", map("operation", "install"), auth("admin")).statusCode());
    }

    private Map<String, Object> prefs(String user) throws Exception {
        return result(h.get(PREFS, auth(user)));
    }

    private void enable(boolean enabled) throws Exception {
        result(h.json("POST", PREFS, map("revision", prefs("MailSender").get("revision"), "enabled", enabled), auth("MailSender")));
    }

    private String report() throws Exception {
        return result(h.json("POST", REPORTS, map("short_description", "VPN failed", "description", "Remote access", "key", id()), auth("MailSender")))
                .get("incident_id").toString();
    }

    private Map<String, Object> receipt(String id) throws Exception {
        return result(h.get(REPORTS + "/" + id, auth("MailSender")));
    }

    private void state(String id, String state) throws Exception {
        result(h.json("PATCH", "/api/now/table/incident/" + id, map("state", state), auth("admin")));
    }

    private void ask(String id) throws Exception {
        if (!"In progress".equals(receipt(id).get("status"))) state(id, "2");
        result(h.json("POST", "/api/openservice/incidents/" + id + "/family",
                map("operation", "ask_caller", "revision", receipt(id).get("revision"), "question", "Which gateway failed?", "max_attempts", 2, "wait_days", 1),
                auth("MailAgent")));
    }

    /** Runs one delivery pass and returns the delivered message, or null when nothing was sent. */
    private String deliver() throws Exception {
        try (var sink = new MailSink()) {
            new DeliveryWorker(new Store(h.environment), new SmtpDelivery(OutboxTest.mail(sink))).runOne(System.currentTimeMillis() + 100);
            return sink.messages.poll(2, java.util.concurrent.TimeUnit.SECONDS);
        }
    }

    private static String thread(String message) {
        var match = Pattern.compile("\\[ref:([0-9a-f]{32})\\]").matcher(message);
        assertTrue(match.find(), message);
        return match.group(1);
    }

    private Map<String, Object> mail(String delivery, String thread, String subject, String text) {
        var body = InboundMailAcceptance.message(delivery, thread);
        body.put("subject", subject);
        body.put("text", text);
        return body;
    }

    private Map<String, Object> submit(Map<String, Object> body) throws Exception {
        return InboundMailAcceptance.submit(h, ids, body);
    }

    private int status(Map<String, Object> body) throws Exception {
        return h.json("POST", InboundMailAcceptance.api(ids[0]), body, "Bearer " + ids[1]).statusCode();
    }

    private long count(String sql, Object... params) throws Exception {
        try (var db = h.store.open()) {
            return db.count(sql, params);
        }
    }

    private void sql(String sql, Object... params) throws Exception {
        try (var db = h.store.open()) {
            db.update(sql, params);
            db.connection.commit();
        }
    }

    private void journey() throws Exception {
        setup();
        var initial = prefs("MailSender");
        assertEquals(Map.of("enabled", 0, "revision", 0, "verified_email", true, "mailbox", true), initial);
        assertEquals(403, h.get(PREFS, auth("MailAgent")).statusCode());
        assertEquals(400, h.get(PREFS + "?x=y", auth("MailSender")).statusCode());
        assertEquals(400, h.json("POST", PREFS, map("enabled", true), auth("MailSender")).statusCode());
        assertEquals(400, h.json("POST", PREFS, map("revision", 0, "enabled", "true"), auth("MailSender")).statusCode());
        assertEquals(409, h.json("POST", PREFS, map("revision", 5, "enabled", true), auth("MailSender")).statusCode());
        assertEquals(405, h.json("PUT", PREFS, map(), auth("MailSender")).statusCode());
        assertEquals(302, h.get("/reported-incidents/email", auth("MailSender")).statusCode());
        assertEquals(400, h.protectedForm("/reported-incidents/email", map("revision", "0", "enabled", "maybe"), auth("MailSender")).statusCode());
        assertEquals(400, h.protectedForm("/reported-incidents/email", map("revision", "zero", "enabled", "true"), auth("MailSender")).statusCode());
        assertEquals(302, h.protectedForm("/reported-incidents/email", map("revision", "0", "enabled", "true"), auth("MailSender")).statusCode());
        assertEquals(1, prefs("MailSender").get("enabled"));
        assertTrue(html(h.get("/reported-incidents", auth("MailSender"))).contains("Turn off email updates"));
        assertFalse(html(h.get("/reported-incidents", auth("admin"))).contains("Email updates"));

        // Desk question → email with reply reference → emailed answer resumes work.
        String id = report();
        ask(id);
        String question = deliver();
        assertNotNull(question);
        String thread = thread(question);
        assertTrue(question.contains("Information requested for " + receipt(id).get("number")), question);
        assertTrue(question.contains("Reply-To: help@opensoft.test"), question);
        assertTrue(question.contains("Which gateway failed?"), question);
        assertTrue(question.contains("https://example.invalid/reported-incidents/" + id), question);
        assertEquals(1, count("SELECT COUNT(*) FROM os_incident_mail WHERE state='queued'"));
        var foreign = mail("foreign", thread, "Re: question", "Not mine");
        foreign.put("sender", "other@example.test");
        assertEquals(404, status(foreign));
        var answer = mail("answer-1", thread, "Re: Information requested", "The west gateway <script>");
        var first = submit(answer);
        assertEquals(false, first.get("duplicate"));
        assertEquals("In progress", object(first.get("record")).get("status"));
        assertEquals(true, submit(answer).get("duplicate"));
        assertEquals(1, count("SELECT COUNT(*) FROM os_report_reply WHERE incident_id=? AND body=?", id, "The west gateway <script>"));
        assertEquals(1, count("SELECT COUNT(*) FROM os_notice_target WHERE target_id=? AND kind='caller_desk'", id));
        assertNull(deliver());
        // "Please reopen" on an incident that is already being worked is an ordinary public reply.
        assertEquals("In progress", object(submit(mail("open-reopen", thread, "Please reopen", "More detail")).get("record")).get("status"));
        assertEquals(1, count("SELECT COUNT(*) FROM os_report_reply WHERE incident_id=? AND body='More detail'", id));

        // Resolution email → "Please reopen" reply reopens the resolved incident.
        state(id, "6");
        String resolved = deliver();
        assertNotNull(resolved);
        assertEquals(thread, thread(resolved));
        assertTrue(resolved.contains("Resolved: " + receipt(id).get("number")), resolved);
        assertTrue(resolved.contains("Please reopen"), resolved);
        // The employee spoke last, so the earlier desk question is not presented as the latest update.
        assertFalse(resolved.contains("Latest public update"), resolved);
        assertEquals("In progress", object(submit(mail("reopen-1", thread, "RE: please   REOPEN", "Still failing")).get("record")).get("status"));
        assertEquals(3, count("SELECT COUNT(*) FROM os_event WHERE record_id=? AND action='mail.received'", id));

        // A closed incident rejects ordinary replies; "Please reopen" opens the linked follow-up.
        state(id, "6");
        assertNotNull(deliver());
        result(h.json("POST", REPORTS + "/" + id, map("operation", "accept", "revision", receipt(id).get("revision"), "message", "Fixed"), auth("MailSender")));
        assertEquals(409, status(mail("closed-1", thread, "Re: thanks", "It broke again")));
        var followup = submit(mail("closed-2", thread, "Please reopen", "It broke again"));
        String next = object(followup.get("record")).get("incident_id").toString();
        assertNotEquals(id, next);
        assertEquals("It broke again", receipt(next).get("details"));
        assertEquals(next, object(submit(mail("closed-2", thread, "Please reopen", "It broke again")).get("record")).get("incident_id"));
        assertEquals(1, count("SELECT COUNT(*) FROM os_incident_followup WHERE original_id=? AND followup_id=?", id, next));
        var admin = result(h.get(InboundMailAcceptance.config(ids[0]), auth("admin")));
        assertTrue(objects(admin.get("receipts")).stream().anyMatch(r -> next.equals(object(r.get("record")).get("sys_id"))));

        // Opting out stops future offers; nothing further is queued.
        enable(false);
        long offered = count("SELECT COUNT(*) FROM os_incident_mail");
        state(next, "2");
        state(next, "6");
        assertEquals(offered, count("SELECT COUNT(*) FROM os_incident_mail"));
        assertNull(deliver());
    }

    private void boundaries() throws Exception {
        setup();
        enable(true);
        // A different email domain has no reply mailbox: the message is skipped, never queued.
        sql("UPDATE os_user SET email='sender@elsewhere.test' WHERE user_id=?", ids[3]);
        assertEquals(false, prefs("MailSender").get("mailbox"));
        String id = report();
        ask(id);
        assertNull(deliver());
        assertEquals(1, count("SELECT COUNT(*) FROM os_incident_mail WHERE state='skipped'"));
        sql("UPDATE os_user SET email='sender@example.test' WHERE user_id=?", ids[3]);

        // Eligibility changes between queueing and transport cancel the message.
        state(id, "2");
        for (String change : List.of("email_verified=0", "active=0", "pref", "state", "access")) {
            state(id, "6");
            String job;
            try (var db = h.store.open()) {
                IncidentMail.queue(h.store, db, System.currentTimeMillis());
                db.connection.commit();
                job = db.one("SELECT job_id FROM os_incident_mail WHERE state='queued' ORDER BY created_at DESC,mail_id DESC LIMIT 1").get("job_id").toString();
            }
            var payload = payload(job);
            try (var db = h.store.open()) {
                assertTrue(IncidentMail.valid(db, payload));
                for (String key : List.of("email", "body", "thread_id", "reply_to", "number")) {
                    var altered = new LinkedHashMap<>(payload);
                    altered.put(key, "changed");
                    assertFalse(IncidentMail.valid(db, altered));
                }
                var missing = new LinkedHashMap<>(payload);
                missing.put("mail_id", id());
                assertFalse(IncidentMail.valid(db, missing));
            }
            switch (change) {
                case "pref" -> enable(false);
                case "state" -> state(id, "2");
                case "access" -> {
                    try (var db = h.store.open()) {
                        String admin = PlatformFoundationTest.bind(db);
                        RecordAccess.change(db, Service.record(db, "incident", id), admin, map("visibility", "private", "owner_id", admin));
                        db.connection.commit();
                    }
                }
                default -> sql("UPDATE os_user SET " + change + " WHERE user_id=?", ids[3]);
            }
            try (var db = h.store.open()) {
                assertFalse(IncidentMail.valid(db, payload), change);
            }
            var worker = new DeliveryWorker(h.store, (a, b) -> fail("Ineligible employee must not receive mail: " + change));
            assertTrue(worker.runOne(System.currentTimeMillis() + 100));
            assertEquals("cancelled", job(job).get("state"));
            sql("UPDATE os_user SET email_verified=1,active=1 WHERE user_id=?", ids[3]);
            if (change.equals("pref")) enable(true);
            if (change.equals("access")) {
                try (var db = h.store.open()) {
                    String admin = PlatformFoundationTest.bind(db);
                    RecordAccess.change(db, Service.record(db, "incident", id), admin, map("visibility", "workspace", "owner_id", ""));
                    db.connection.commit();
                }
            }
            if (!change.equals("state")) state(id, "2");
        }

        // A question already answered is not emailed; a thread for another sender cannot act.
        ask2(id);
        String forged = id();
        sql("INSERT INTO os_inbound_mail_thread(thread_id,mailbox_id,sender_id,record_id,created) VALUES(?,?,?,?,?)", forged, ids[0], ids[4], id, now());
        var foreign = mail("forged", forged, "Re", "Not my report");
        foreign.put("sender", "other@example.test");
        assertEquals(404, status(foreign));
        assertEquals(0, count("SELECT COUNT(*) FROM os_inbound_mail_receipt WHERE delivery_id='forged'"));

        // A resolution without any public desk update omits the update section.
        String quiet = report();
        state(quiet, "2");
        state(quiet, "6");
        String message = deliver();
        assertTrue(message.contains("Resolved: "), message);
        assertFalse(message.contains("Latest public update"), message);
        // A desk reply that is the newest public entry is included.
        String noted = report();
        state(noted, "2");
        result(h.json("POST", REPORTS + "/" + noted, map("body", "Replaced the toner", "key", id()), auth("MailAgent")));
        state(noted, "6");
        String update = deliver();
        assertTrue(update.contains("Latest public update:"), update);
        assertTrue(update.contains("Replaced the toner"), update);
    }

    private Map<String, Object> job(String job) throws Exception {
        try (var db = h.store.open()) {
            return db.one("SELECT * FROM os_outbox WHERE job_id=?", job);
        }
    }

    /** Ask, then let the employee answer in the portal before the worker queues the email. */
    private void ask2(String id) throws Exception {
        ask(id);
        result(h.json("POST", REPORTS + "/" + id, map("body", "Answered in the portal", "key", id()), auth("MailSender")));
        assertNull(deliver());
        assertTrue(count("SELECT COUNT(*) FROM os_incident_mail WHERE state='skipped'") >= 2);
    }

    private Map<String, Object> payload(String job) throws Exception {
        return Outbox.decrypt(h.store.secret, job(job).get("envelope").toString());
    }

    /** F1: a full outbox must not stop the worker from sending jobs that are already queued. */
    private void queueFull() throws Exception {
        setup();
        enable(true);
        String first = report();
        ask(first);
        try (var db = h.store.open()) {
            IncidentMail.queue(h.store, db, System.currentTimeMillis());
            db.connection.commit();
        }
        String ready;
        try (var db = h.store.open()) {
            ready = db.one("SELECT job_id FROM os_incident_mail WHERE incident_id=? AND state='queued'", first).get("job_id").toString();
        }
        String second = report();
        ask(second);
        assertEquals(1, count("SELECT COUNT(*) FROM os_incident_mail WHERE incident_id=? AND state='pending'", second));
        BriefingMailAcceptance.fill(h, 1000);
        var sent = new ArrayList<String>();
        var worker = new DeliveryWorker(new Store(h.environment), (job, payload) -> sent.add(job));
        assertTrue(assertDoesNotThrow(() -> worker.runOne(System.currentTimeMillis() + 100),
                "A full outbox with a pending incident email must not stop ready jobs being sent"));
        assertEquals(List.of(ready), sent);
        assertEquals("delivered", job(ready).get("state"));
        assertEquals(1, count("SELECT COUNT(*) FROM os_incident_mail WHERE incident_id=? AND state='pending'", second));
    }

    /** F3: overlapping queue transactions on PostgreSQL keep one thread, one job and a deliverable email. */
    private void overlap() throws Exception {
        // SQLite admits one writer and fails a stale snapshot's write, so two queue transactions cannot overlap there.
        if (!h.store.postgres) return;
        setup();
        enable(true);
        String id = report();
        ask(id);
        try (var first = h.store.open()) {
            IncidentMail.queue(h.store, first, System.currentTimeMillis());
            var second = java.util.concurrent.CompletableFuture.runAsync(() -> {
                try (var db = h.store.open()) {
                    IncidentMail.queue(h.store, db, System.currentTimeMillis());
                    db.connection.commit();
                } catch (Exception failure) {
                    throw new java.util.concurrent.CompletionException(failure);
                }
            });
            BriefingMailAcceptance.blocked(h, second);
            first.connection.commit();
            second.get(10, java.util.concurrent.TimeUnit.SECONDS);
        }
        String job;
        Object stored;
        try (var db = h.store.open()) {
            var mail = db.one("SELECT job_id,thread_id FROM os_incident_mail WHERE incident_id=?", id);
            job = mail.get("job_id").toString();
            stored = mail.get("thread_id");
        }
        assertEquals(1, count("SELECT COUNT(*) FROM os_outbox WHERE kind='email.incident'"));
        assertEquals(stored, payload(job).get("thread_id"), "The mail row and its queued job must name the same reply thread");
        assertEquals(1, count("SELECT COUNT(*) FROM os_inbound_mail_thread WHERE sender_id=? AND record_id=?", ids[3], id));
        String question = deliver();
        assertNotNull(question, "The employee must receive the question email");
        assertEquals(stored, thread(question));
    }

    /** F4: the mailbox's receipts link each record on its own table. */
    private void links() throws Exception {
        setup();
        enable(true);
        String id = report();
        ask(id);
        String thread = thread(deliver());
        submit(mail("answer-1", thread, "Re: Information requested", "The west gateway"));
        String request = object(submit(InboundMailAcceptance.message("request-1", "")).get("record")).get("sys_id").toString();
        String page = html(h.get("/admin/inbound-mail/" + ids[0], auth("admin")));
        assertTrue(page.contains("href=\"/record/incident/" + id + "\""), "Incident receipt must link /record/incident/" + id);
        assertFalse(page.contains("/record/sc_request/" + id), "Incident receipt must not link /record/sc_request/" + id);
        assertTrue(page.contains("href=\"/record/sc_request/" + request + "\""), "Request receipt must link /record/sc_request/" + request);
    }
}
