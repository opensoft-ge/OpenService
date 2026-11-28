package ge.opensoft.openservice;

import static ge.opensoft.openservice.Values.*;
import static ge.opensoft.openservice.MajorIncidentsAcceptance.*;
import static ge.opensoft.openservice.WorkflowSupport.*;
import static org.junit.jupiter.api.Assertions.*;

import java.util.*;
import java.util.concurrent.*;

/** Major incident briefings emailed per recipient, with recheck before transport and targeted resend. */
final class BriefingMailAcceptance {
    private static final String COMMANDER = "MajorCommander", VERIFIED = "MajorOther", UNVERIFIED = "BriefUnverified", QUIET = "BriefQuiet";
    private final WorkflowSupport h;
    private String id, briefing;

    private BriefingMailAcceptance(WorkflowSupport h) {
        this.h = h;
    }

    static void run(WorkflowSupport h) throws Exception {
        CustomerRepliesAcceptance.enable(h.environment, true);
        try {
            new BriefingMailAcceptance(h).journey();
        } finally {
            CustomerRepliesAcceptance.reset(h.environment);
        }
    }

    /** Runs one case with email delivery configured, as a deployment that offers the email channel would be. */
    private interface Case {
        void run(BriefingMailAcceptance test) throws Exception;
    }

    private static void enabled(WorkflowSupport h, Case test) throws Exception {
        CustomerRepliesAcceptance.enable(h.environment, true);
        try {
            test.run(new BriefingMailAcceptance(h));
        } finally {
            CustomerRepliesAcceptance.reset(h.environment);
        }
    }

    static void fullQueue(WorkflowSupport h) throws Exception {
        enabled(h, BriefingMailAcceptance::queueFull);
    }

    static void concurrentQueue(WorkflowSupport h) throws Exception {
        enabled(h, BriefingMailAcceptance::overlap);
    }

    static void disabledDelivery(WorkflowSupport h) throws Exception {
        CustomerRepliesAcceptance.reset(h.environment);
        new BriefingMailAcceptance(h).disabled();
    }

    static void undeliveredResend(WorkflowSupport h) throws Exception {
        enabled(h, BriefingMailAcceptance::undelivered);
    }

    static void disabledResend(WorkflowSupport h) throws Exception {
        enabled(h, BriefingMailAcceptance::resendDisabled);
    }

    static void disabledForm(WorkflowSupport h) throws Exception {
        enabled(h, BriefingMailAcceptance::formDisabled);
    }

    /** Fills the outbox to its active-job cap with exhausted jobs an administrator has not yet retried. */
    static void fill(WorkflowSupport h, int count) throws Exception {
        try (var db = h.store.open()) {
            long now = System.currentTimeMillis();
            for (int i = 0; i < count; i++)
                db.update("INSERT INTO os_outbox(job_id,kind,reference_id,envelope,state,attempts,available_at,expires_at,created_at,lease,error) VALUES(?,'email.recovery',?,'','failed',5,?,?,?,'','DELIVERY_FAILED')",
                        id(), id(), now, now + 86400000L, now);
            db.connection.commit();
        }
    }

    /** Waits until the other transaction is blocked behind this one's locks, or has finished without waiting. */
    static void blocked(WorkflowSupport h, Future<?> other) throws Exception {
        long deadline = System.currentTimeMillis() + 5000;
        while (!other.isDone() && System.currentTimeMillis() < deadline) {
            try (var db = h.store.open()) {
                if (db.count("SELECT COUNT(*) FROM pg_locks WHERE NOT granted") > 0) return;
            }
            Thread.sleep(20);
        }
    }

    private void sql(String statement, Object... values) throws Exception {
        try (var db = h.store.open()) {
            db.update(statement, values);
            db.connection.commit();
        }
    }

    private static String user(WorkflowSupport h, String name) throws Exception {
        try (var db = h.store.open()) {
            return db.one("SELECT user_id FROM os_user WHERE name=?", name).get("user_id").toString();
        }
    }

    private void verify(String name, String email) throws Exception {
        sql("UPDATE os_user SET email=?,email_verified=1 WHERE name=?", email, name);
    }

    /** Runs delivery passes until nothing is ready and returns every accepted message. */
    private List<String> deliver(MailSink sink, long now) throws Exception {
        var worker = new DeliveryWorker(new Store(h.environment), new SmtpDelivery(OutboxTest.mail(sink)));
        while (worker.runOne(now)) {}
        var messages = new ArrayList<String>();
        String message;
        while ((message = sink.messages.poll(messages.isEmpty() ? 2 : 0, TimeUnit.SECONDS)) != null) messages.add(message);
        return messages;
    }

    private List<String> deliver() throws Exception {
        try (var sink = new MailSink()) {
            return deliver(sink, System.currentTimeMillis() + 100);
        }
    }

    private Map<String, Object> edition(int index) throws Exception {
        return objects(page(h, id).get("briefing_history")).get(index);
    }

    private Map<String, String> email(int index) throws Exception {
        var states = new TreeMap<String, String>();
        for (var row : objects(edition(index).get("delivery"))) states.put(row.get("recipient").toString(), row.get("email").toString());
        return states;
    }

    private Map<String, Object> resend(String edition, String name) throws Exception {
        return map("edition_id", edition, "user_id", user(h, name));
    }

    private String job(String edition, String name) throws Exception {
        String user = user(h, name);
        try (var db = h.store.open()) {
            return db.one("SELECT job_id FROM os_brief_delivery WHERE edition=? AND user_id=?", edition, user).get("job_id").toString();
        }
    }

    private void journey() throws Exception {
        setup(h);
        h.account(UNVERIFIED, "agent");
        h.account(QUIET, "agent");
        verify(VERIFIED, "other@desk.test");
        verify(QUIET, "quiet@desk.test");
        sql("UPDATE os_user SET notifications=0 WHERE name=?", QUIET);
        id = incident(h);
        propose(h, id);
        accept(h, id);
        String audience = VERIFIED + "," + UNVERIFIED + "," + QUIET;

        // The channel is an explicit, validated choice; existing callers keep inbox-only schedules.
        var invalid = BriefingAcceptance.schedule("Invalid", VERIFIED, 0, 0);
        invalid.put("email", "yes");
        fail(h, id, "schedule", invalid, COMMANDER, 400);
        invalid.put("email", null);
        fail(h, id, "schedule", invalid, COMMANDER, 400);
        var inboxOnly = BriefingAcceptance.schedule("Inbox only", VERIFIED, 0, 0);
        inboxOnly.put("email", "false");
        String quiet = BriefingAcceptance.plan(send(h, id, "schedule", inboxOnly, COMMANDER), "Inbox only").get("id").toString();
        send(h, id, "send", map("briefing_id", quiet, "message", "No email for this one"), COMMANDER);
        assertEquals(Map.of(VERIFIED, ""), email(0));
        assertTrue(deliver().isEmpty());

        var plan = BriefingAcceptance.schedule("Executive update", audience, 0, 30);
        plan.put("email", true);
        var scheduled = BriefingAcceptance.plan(send(h, id, "schedule", plan, COMMANDER), "Executive update");
        assertEquals(1, scheduled.get("email"));
        briefing = scheduled.get("id").toString();
        send(h, id, "send", map("briefing_id", briefing, "message", "Checkout is failing over to the secondary region."), COMMANDER);
        String first = edition(0).get("id").toString();
        // Notifications off means no inbox notice and no email; the others wait for the delivery worker.
        assertEquals(Map.of(QUIET, "skipped", UNVERIFIED, "pending", VERIFIED, "pending"), email(0));
        assertEquals("disabled", objects(edition(0).get("delivery")).stream().filter(r -> r.get("recipient").equals(QUIET)).findFirst().orElseThrow().get("outcome"));

        var messages = deliver();
        assertEquals(1, messages.size());
        String number = get(h, "/api/now/table/incident/" + id, "admin").get("number").toString();
        String message = messages.getFirst();
        assertTrue(message.contains("To: other@desk.test"), message);
        assertTrue(message.contains("Subject: Major incident " + number + ": Executive update"), message);
        assertTrue(message.contains("Checkout is failing over to the secondary region."), message);
        assertTrue(message.contains("https://example.invalid/record/incident/" + id + "/major#briefings"), message);
        assertEquals(Map.of(QUIET, "skipped", UNVERIFIED, "skipped", VERIFIED, "delivered"), email(0));
        // Recipients never see other people's email status.
        assertFalse(objects(get(h, api(id), VERIFIED).get("briefing_history")).getFirst().containsKey("delivery"));

        // Only the commander can resend, only for this incident's skipped, failed or cancelled email.
        fail(h, id, "resend", resend(first, UNVERIFIED), VERIFIED, 403);
        fail(h, id, "resend", resend(first, VERIFIED), COMMANDER, 409);
        fail(h, id, "resend", resend(id(), UNVERIFIED), COMMANDER, 404);
        String other = incident(h);
        propose(h, other);
        accept(h, other);
        fail(h, other, "resend", resend(first, UNVERIFIED), COMMANDER, 404);

        // Resending while the address is still unverified is skipped again; after verification it is sent once.
        send(h, id, "resend", resend(first, UNVERIFIED), COMMANDER);
        assertEquals("pending", email(0).get(UNVERIFIED));
        fail(h, id, "resend", resend(first, UNVERIFIED), COMMANDER, 409);
        assertTrue(deliver().isEmpty());
        assertEquals("skipped", email(0).get(UNVERIFIED));
        verify(UNVERIFIED, "unverified@desk.test");
        send(h, id, "resend", resend(first, UNVERIFIED), COMMANDER);
        messages = deliver();
        assertEquals(1, messages.size());
        assertTrue(messages.getFirst().contains("To: unverified@desk.test"));
        assertEquals(Map.of(QUIET, "skipped", UNVERIFIED, "delivered", VERIFIED, "delivered"), email(0));

        // A mail server that keeps refusing exhausts retries; the commander resends that recipient alone.
        send(h, id, "send", map("briefing_id", briefing, "message", "Secondary region serving 80 percent of traffic."), COMMANDER);
        String second = edition(0).get("id").toString();
        try (var sink = new MailSink()) {
            sink.reject.set(1000);
            for (int attempt = 1; attempt <= 6; attempt++) deliver(sink, System.currentTimeMillis() + attempt * 400_000L);
            assertTrue(sink.messages.isEmpty());
        }
        assertEquals(Map.of(QUIET, "skipped", UNVERIFIED, "failed", VERIFIED, "failed"), email(0));
        String failed = job(second, VERIFIED);
        send(h, id, "resend", resend(second, VERIFIED), COMMANDER);
        try (var db = h.store.open()) {
            PlatformFoundationTest.bind(db);
            assertEquals("SUPERSEDED", db.one("SELECT error FROM os_outbox WHERE job_id=?", failed).get("error"));
            // The superseded job can no longer be revived from the delivery queue.
            assertEquals(409, assertThrows(Failure.class, () -> Outbox.retry(db, db.viewerId, failed)).status);
        }
        messages = deliver();
        assertEquals(1, messages.size());
        assertTrue(messages.getFirst().contains("To: other@desk.test"));
        assertTrue(messages.getFirst().contains("Secondary region serving 80 percent of traffic."));
        assertEquals(Map.of(QUIET, "skipped", UNVERIFIED, "failed", VERIFIED, "delivered"), email(0));
        assertEquals(Map.of(QUIET, "skipped", UNVERIFIED, "delivered", VERIFIED, "delivered"), email(1));

        // Eligibility changes between queueing and transport cancel the message.
        send(h, id, "send", map("briefing_id", briefing, "message", "Restricted detail."), COMMANDER);
        String third = edition(0).get("id").toString();
        var worker = new DeliveryWorker(new Store(h.environment), (job, payload) -> fail("Nothing should be sent"));
        try (var db = h.store.open()) {
            MajorBriefings.queue(h.store, db, System.currentTimeMillis());
            db.connection.commit();
        }
        assertEquals(Map.of(QUIET, "skipped", UNVERIFIED, "queued", VERIFIED, "queued"), email(0));
        String admin;
        try (var db = h.store.open()) {
            admin = RecordAccess.owner(db, "admin");
        }
        ProblemInvestigationsAcceptance.access(h, "incident", id, "private", admin);
        sql("UPDATE os_user SET email='changed@desk.test' WHERE name=?", UNVERIFIED);
        while (worker.runOne(System.currentTimeMillis() + 100)) {}
        ProblemInvestigationsAcceptance.access(h, "incident", id, "workspace", "");
        assertEquals(Map.of(QUIET, "skipped", UNVERIFIED, "cancelled", VERIFIED, "cancelled"), email(0));
        String verified = user(h, VERIFIED);
        try (var db = h.store.open()) {
            assertEquals(2, db.count("SELECT COUNT(*) FROM os_outbox WHERE kind='email.briefing' AND error='LINK_UNAVAILABLE'"));
            assertFalse(MajorBriefings.valid(db, map("edition", third, "user_id", verified)));
            assertFalse(MajorBriefings.valid(db, map("edition", id(), "user_id", verified)));
        }
        send(h, id, "resend", resend(third, VERIFIED), COMMANDER);
        messages = deliver();
        assertEquals(1, messages.size());
        assertTrue(messages.getFirst().contains("Restricted detail."));

        // Deactivated accounts and tampered payloads never send.
        send(h, id, "send", map("briefing_id", briefing, "message", "Final check."), COMMANDER);
        try (var db = h.store.open()) {
            MajorBriefings.queue(h.store, db, System.currentTimeMillis());
            db.update("UPDATE os_user SET active=0 WHERE name=?", UNVERIFIED);
            db.connection.commit();
        }
        String fourth = edition(0).get("id").toString(), queued = job(fourth, VERIFIED);
        try (var db = h.store.open()) {
            var job = db.one("SELECT envelope FROM os_outbox WHERE job_id=?", queued);
            var payload = Outbox.decrypt(h.store.secret, job.get("envelope").toString());
            assertTrue(MajorBriefings.valid(db, payload));
            payload.put("message", "Forged");
            assertFalse(MajorBriefings.valid(db, payload));
        }
        messages = deliver();
        assertEquals(1, messages.size());
        assertTrue(messages.getFirst().contains("To: other@desk.test"));
        assertEquals("cancelled", email(0).get(UNVERIFIED));

        // Retention may remove a finished job; the history says so instead of guessing.
        sql("DELETE FROM os_outbox WHERE job_id=?", job(fourth, VERIFIED));
        assertEquals("retained", email(0).get(VERIFIED));

        // Resend belongs to the active outage, like sending.
        send(h, id, "restore", map("outcome", "Checkout recovered"), COMMANDER);
        fail(h, id, "resend", resend(fourth, UNVERIFIED), COMMANDER, 400);
        try (var db = h.store.open()) {
            assertEquals(0, db.count("SELECT COUNT(*) FROM os_brief_delivery WHERE email='pending'"));
        }
    }

    private String schedule(String title, String audience) throws Exception {
        var plan = BriefingAcceptance.schedule(title, audience, 0, 30);
        plan.put("email", true);
        return BriefingAcceptance.plan(send(h, id, "schedule", plan, COMMANDER), title).get("id").toString();
    }

    private void declared() throws Exception {
        setup(h);
        verify(VERIFIED, "other@desk.test");
        id = incident(h);
        propose(h, id);
        accept(h, id);
    }

    /** F1: a full outbox must not stop the worker from sending jobs that are already queued. */
    private void queueFull() throws Exception {
        declared();
        briefing = schedule("Executive update", VERIFIED);
        send(h, id, "send", map("briefing_id", briefing, "message", "First update"), COMMANDER);
        try (var db = h.store.open()) {
            MajorBriefings.queue(h.store, db, System.currentTimeMillis());
            db.connection.commit();
        }
        String ready = job(edition(0).get("id").toString(), VERIFIED);
        send(h, id, "send", map("briefing_id", briefing, "message", "Second update"), COMMANDER);
        assertEquals("pending", email(0).get(VERIFIED));
        fill(h, 1000);
        var sent = new ArrayList<String>();
        var worker = new DeliveryWorker(new Store(h.environment), (job, payload) -> sent.add(job));
        assertTrue(assertDoesNotThrow(() -> worker.runOne(System.currentTimeMillis() + 100),
                "A full outbox with a pending briefing delivery must not stop ready jobs being sent"));
        assertEquals(List.of(ready), sent);
        assertEquals("delivered", email(1).get(VERIFIED));
        assertEquals("pending", email(0).get(VERIFIED));
    }

    /** F2: overlapping queue transactions on PostgreSQL create one job and send one message. */
    private void overlap() throws Exception {
        // SQLite admits one writer and fails a stale snapshot's write, so two queue transactions cannot overlap there.
        if (!h.store.postgres) return;
        declared();
        briefing = schedule("Executive update", VERIFIED);
        send(h, id, "send", map("briefing_id", briefing, "message", "Checkout is failing over."), COMMANDER);
        String edition = edition(0).get("id").toString();
        try (var first = h.store.open()) {
            MajorBriefings.queue(h.store, first, System.currentTimeMillis());
            var second = CompletableFuture.runAsync(() -> {
                try (var db = h.store.open()) {
                    MajorBriefings.queue(h.store, db, System.currentTimeMillis());
                    db.connection.commit();
                } catch (Exception failure) {
                    throw new CompletionException(failure);
                }
            });
            blocked(h, second);
            first.connection.commit();
            second.get(10, TimeUnit.SECONDS);
        }
        try (var db = h.store.open()) {
            assertEquals(1, db.count("SELECT COUNT(*) FROM os_outbox WHERE kind='email.briefing'"),
                    "One pending delivery must yield exactly one email.briefing job");
        }
        var messages = deliver();
        assertEquals(1, messages.size(), "The recipient must receive the briefing once");
        assertEquals("delivered", email(0).get(VERIFIED));
        assertFalse(job(edition, VERIFIED).isEmpty());
    }

    /** F5: like customer replies, the email channel is refused when delivery is not enabled. */
    private void disabled() throws Exception {
        declared();
        var plan = BriefingAcceptance.schedule("Executive update", VERIFIED, 0, 30);
        plan.put("email", true);
        var response = h.json("POST", api(id), body(h, id, "schedule", plan), auth(COMMANDER));
        assertEquals(409, response.statusCode(), html(response));
        assertTrue(html(response).contains("Email delivery is not enabled"), html(response));
        assertTrue(objects(get(h, api(id), COMMANDER).get("briefings")).isEmpty());
        BriefingAcceptance.plan(send(h, id, "schedule", BriefingAcceptance.schedule("Inbox only", VERIFIED, 0, 0), COMMANDER), "Inbox only");
    }

    /** F6: resend only offers email for an edition that reached the recipient's inbox. */
    private void undelivered() throws Exception {
        declared();
        h.account(QUIET, "agent");
        verify(QUIET, "quiet@desk.test");
        briefing = schedule("Executive update", VERIFIED + "," + QUIET);
        sql("UPDATE os_user SET active=0 WHERE name=?", VERIFIED);
        sql("UPDATE os_user SET notifications=0 WHERE name=?", QUIET);
        send(h, id, "send", map("briefing_id", briefing, "message", "Not in either inbox."), COMMANDER);
        String edition = edition(0).get("id").toString();
        var outcomes = new TreeMap<String, Object>();
        for (var row : objects(edition(0).get("delivery"))) outcomes.put(row.get("recipient").toString(), row.get("outcome"));
        assertEquals(Map.of(QUIET, "disabled", VERIFIED, "unavailable"), outcomes);
        assertEquals(Map.of(QUIET, "skipped", VERIFIED, "skipped"), email(0));
        sql("UPDATE os_user SET active=1 WHERE name=?", VERIFIED);
        sql("UPDATE os_user SET notifications=1 WHERE name=?", QUIET);
        fail(h, id, "resend", resend(edition, VERIFIED), COMMANDER, 409);
        fail(h, id, "resend", resend(edition, QUIET), COMMANDER, 409);
        assertEquals(Map.of(QUIET, "skipped", VERIFIED, "skipped"), email(0));
    }

    /** The commander's HTML workbench briefing panel. */
    private String panel() throws Exception {
        var response = h.get("/record/incident/" + id + "/major", auth(COMMANDER));
        assertEquals(200, response.statusCode(), html(response));
        String page = html(response);
        int start = page.indexOf("id=\"briefings\"");
        assertTrue(start >= 0, page);
        return page.substring(start, page.indexOf("</section>", start));
    }

    /** F11: with delivery disabled the worker never runs, so resend is refused and not offered. */
    private void resendDisabled() throws Exception {
        declared();
        briefing = schedule("Executive update", VERIFIED);
        send(h, id, "send", map("briefing_id", briefing, "message", "Checkout is failing over."), COMMANDER);
        String edition = edition(0).get("id").toString();
        try (var sink = new MailSink()) {
            sink.reject.set(1000);
            for (int attempt = 1; attempt <= 6; attempt++) deliver(sink, System.currentTimeMillis() + attempt * 400_000L);
        }
        assertEquals(Map.of(VERIFIED, "failed"), email(0));
        String failed = job(edition, VERIFIED);
        assertTrue(panel().contains("value=\"resend\""), "With delivery enabled the failed email can be sent again");
        CustomerRepliesAcceptance.reset(h.environment);
        var response = h.json("POST", api(id), body(h, id, "resend", resend(edition, VERIFIED)), auth(COMMANDER));
        assertEquals(409, response.statusCode(), html(response));
        assertTrue(html(response).contains("Email delivery is not enabled"), html(response));
        assertEquals(Map.of(VERIFIED, "failed"), email(0));
        assertEquals(failed, job(edition, VERIFIED));
        try (var db = h.store.open()) {
            assertEquals(0, db.count("SELECT COUNT(*) FROM os_outbox WHERE error='SUPERSEDED'"));
        }
        assertFalse(panel().contains("value=\"resend\""), "With delivery disabled the workbench must not offer Email again");
    }

    /** F12: the schedule form offers the email channel only when delivery is enabled. */
    private void formDisabled() throws Exception {
        declared();
        assertTrue(panel().contains("name=\"email\""), "With delivery enabled the email checkbox renders");
        CustomerRepliesAcceptance.reset(h.environment);
        String panel = panel();
        assertFalse(panel.contains("name=\"email\""), "With delivery disabled the schedule form must not offer email");
        assertTrue(panel.contains("enabled"), "With delivery disabled the form must note that email needs delivery enabled: " + panel);
    }
}
