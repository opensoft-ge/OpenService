package ge.opensoft.openservice;

import static ge.opensoft.openservice.EmployeeCasesAcceptance.result;
import static ge.opensoft.openservice.Values.*;
import static ge.opensoft.openservice.WorkflowSupport.*;
import static org.junit.jupiter.api.Assertions.*;

import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.regex.Pattern;

/** A mail server posts raw RFC 5322 messages; OpenService classifies, authenticates and acts on them. */
final class RawInboundMailAcceptance {
    static final String TRUSTED = "Authentication-Results: mx.example.test; spf=pass smtp.mailfrom=example.test;"
            + " dkim=pass header.d=example.test; dmarc=pass (p=reject) header.from=example.test\r\n";
    private final WorkflowSupport h;
    private String[] ids;

    private RawInboundMailAcceptance(WorkflowSupport h) {
        this.h = h;
    }

    static void run(WorkflowSupport h) throws Exception {
        new RawInboundMailAcceptance(h).journey();
    }

    static void ignored(WorkflowSupport h) throws Exception {
        new RawInboundMailAcceptance(h).filters();
    }

    static void boundaries(WorkflowSupport h) throws Exception {
        new RawInboundMailAcceptance(h).limits();
    }

    static void quotes(WorkflowSupport h) throws Exception {
        new RawInboundMailAcceptance(h).inlineAnswers();
    }

    static void redelivery(WorkflowSupport h) throws Exception {
        new RawInboundMailAcceptance(h).redeliveredAfterChange();
    }

    static String mail(String headers, String from, String subject, String body) {
        return headers + "From: Mail Sender <" + from + ">\r\nTo: help@opensoft.test\r\nSubject: " + subject
                + "\r\nMessage-ID: <" + id() + "@mail.example.test>\r\nMIME-Version: 1.0\r\nContent-Type: text/plain; charset=UTF-8\r\n\r\n"
                + body.replace("\n", "\r\n");
    }

    static String mail(String subject, String body) {
        return mail(TRUSTED, "sender@example.test", subject, body);
    }

    private String path() {
        return InboundMailAcceptance.api(ids[0]) + "/raw";
    }

    private java.net.http.HttpResponse<byte[]> post(String message) throws Exception {
        return h.request("POST", path(), message.getBytes(StandardCharsets.UTF_8), "message/rfc822", "Bearer " + ids[1]);
    }

    private Map<String, Object> raw(String message) throws Exception {
        return result(post(message));
    }

    private void configure(String authserv) throws Exception {
        var current = object(result(h.get(InboundMailAcceptance.config(ids[0]), auth("admin"))).get("mailbox"));
        var settings = InboundMailAcceptance.settings(((Number) current.get("revision")).intValue(), true);
        settings.put("authserv_id", authserv);
        assertEquals(200, h.json("POST", InboundMailAcceptance.config(ids[0]), settings, auth("admin")).statusCode());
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

    private Map<String, Object> request(Map<String, Object> result) throws Exception {
        return result(h.get("/api/now/table/sc_request/" + object(result.get("record")).get("sys_id"), auth("MailSender")));
    }

    private void journey() throws Exception {
        ids = InboundMailAcceptance.setup(h);
        assertEquals(302, h.protectedForm("/admin/starter-desk", map("operation", "install"), auth("admin")).statusCode());
        assertEquals(409, post(mail("Laptop", "Mine broke")).statusCode(), "raw mail needs a configured server identifier");
        configure(" MX.Example.Test ");
        assertEquals("mx.example.test", object(result(h.get(InboundMailAcceptance.config(ids[0]), auth("admin"))).get("mailbox")).get("authserv_id"));

        // A new message opens an owned request with only the new text.
        String first = mail("Laptop screen", "My laptop screen flickers <script>\n\nOn Mon, 30 Nov 2026, Desk wrote:\n> earlier text");
        var created = raw(first);
        assertEquals("new", created.get("outcome"));
        assertEquals(false, created.get("duplicate"));
        var item = request(created);
        assertEquals("Laptop screen", item.get("short_description"));
        assertEquals("My laptop screen flickers <script>", item.get("description"));
        String thread = created.get("thread_id").toString(), record = item.get("sys_id").toString(), number = item.get("number").toString();
        long requests = count("SELECT COUNT(*) FROM os_record WHERE \"table\"='sc_request'");
        var again = raw(first);
        assertEquals(true, again.get("duplicate"), "a redelivered message changes nothing");
        assertEquals(thread, again.get("thread_id"));
        assertEquals(requests, count("SELECT COUNT(*) FROM os_record WHERE \"table\"='sc_request'"));

        // Replies follow the watermark, or a reply prefix with the record number.
        var reply = raw(mail("RE: Laptop screen [ref:" + thread + "]", "It still flickers\n\n-----Original Message-----\nFrom: desk"));
        assertEquals("reply", reply.get("outcome"));
        assertEquals(record, object(reply.get("record")).get("sys_id"));
        var numbered = raw(mail("Re: " + number + " update", "Now it is black"));
        assertEquals("reply", numbered.get("outcome"));
        assertEquals(thread, numbered.get("thread_id"));
        var inBody = raw(mail("Screen", "Any news?\n\nSee [ref:" + thread + "]"));
        assertEquals("reply", inBody.get("outcome"), "the last watermark in the body counts");
        assertEquals(1, count("SELECT COUNT(*) FROM os_record WHERE sys_id=?", record));
        assertEquals(4, count("SELECT COUNT(*) FROM os_inbound_mail_receipt WHERE thread_id=? AND delivery_id LIKE 'mid-%' AND record_id=?", thread, record));
        var foreign = raw(mail("RE: [ref:" + id() + "]", "Someone else's reference"));
        assertEquals("new", foreign.get("outcome"), "an unknown reference never reaches another thread");

        // A forward with the forwarded block opens a new request even when it carries the reference.
        var forward = raw(mail("Fwd: Laptop screen [ref:" + thread + "]",
                "Please look at this too\n\n---------- Forwarded message ---------\nFrom: Colleague <colleague@example.test>\nSubject: Printer\n\nThe printer jams"));
        assertEquals("forward", forward.get("outcome"));
        assertNotEquals(record, object(forward.get("record")).get("sys_id"));
        assertTrue(request(forward).get("description").toString().contains("The printer jams"));
        var notForward = raw(mail("Fw: [ref:" + thread + "]", "Forward prefix without a forwarded message"));
        assertEquals("reply", notForward.get("outcome"));

        // HTML-only mail is reduced to its text.
        String html = mail(TRUSTED, "sender@example.test", "Html", "").replace("text/plain", "text/html")
                + "<p>Dock &amp; charger <b>missing</b></p><br>Thanks";
        assertEquals("Dock & charger missing\n\nThanks", request(raw(html)).get("description"));

        // Missing or long subjects, multipart bodies and unknown own message references.
        var untitled = raw(mail("Laptop", "No subject line").replaceFirst("Subject: Laptop\r\n", ""));
        assertEquals("Email request", request(untitled).get("short_description"));
        assertEquals(160, request(raw(mail("S".repeat(200), "Long subject"))).get("short_description").toString().length());
        String alternative = mail("Parts", "").replace("text/plain; charset=UTF-8", "multipart/alternative; boundary=p")
                + "--p\r\nContent-Type: text/html\r\n\r\n<p>Html copy</p>\r\n--p\r\nContent-Type: text/plain\r\n\r\nPlain copy\r\n--p--\r\n";
        assertEquals("Plain copy", request(raw(alternative)).get("description"));
        String mixed = mail("Mixed", "").replace("text/plain; charset=UTF-8", "multipart/mixed; boundary=m")
                + "--m\r\nContent-Type: text/plain\r\nContent-Disposition: attachment; filename=a.txt\r\n\r\nAttached notes\r\n"
                + "--m\r\nContent-Type: image/png\r\n\r\nxx\r\n--m\r\nContent-Type: text/html\r\n\r\n<p>First html</p>\r\n"
                + "--m\r\nContent-Type: text/html\r\n\r\n<p>Second html</p>\r\n--m--\r\n";
        assertEquals("First html", request(raw(mixed)).get("description"), "attachments are skipped and the first html part is used");
        var unknownOwn = raw(mail("References: <" + id() + "@openservice.invalid>\r\n" + TRUSTED, "sender@example.test", "Status", "Any update?"));
        assertEquals("new", unknownOwn.get("outcome"));

        // A reply to the desk's question email is matched by In-Reply-To alone and resumes the incident.
        result(h.json("POST", IncidentMailAcceptance.PREFS, map("revision", result(h.get(IncidentMailAcceptance.PREFS, auth("MailSender"))).get("revision"), "enabled", true), auth("MailSender")));
        String incident = result(h.json("POST", IncidentMailAcceptance.REPORTS, map("short_description", "VPN failed", "description", "Remote access", "key", id()), auth("MailSender"))).get("incident_id").toString();
        result(h.json("PATCH", "/api/now/table/incident/" + incident, map("state", "2"), auth("admin")));
        result(h.json("POST", "/api/openservice/incidents/" + incident + "/family", map("operation", "ask_caller",
                "revision", result(h.get(IncidentMailAcceptance.REPORTS + "/" + incident, auth("MailSender"))).get("revision"),
                "question", "Which gateway failed?", "max_attempts", 2, "wait_days", 1), auth("MailAgent")));
        String question;
        try (var sink = new MailSink()) {
            new DeliveryWorker(new Store(h.environment), new SmtpDelivery(OutboxTest.mail(sink))).runOne(System.currentTimeMillis() + 100);
            question = sink.messages.poll(2, java.util.concurrent.TimeUnit.SECONDS);
        }
        var messageId = Pattern.compile("(?im)^Message-ID: (<[^>]+>)").matcher(question);
        assertTrue(messageId.find(), question);
        var answer = raw(mail("In-Reply-To: " + messageId.group(1) + "\r\nReferences: " + messageId.group(1) + "\r\n" + TRUSTED,
                "sender@example.test", "Gateway", "The east gateway\n\nOn Tue, 1 Dec 2026, Desk wrote:\n> Which gateway failed?"));
        assertEquals("reply", answer.get("outcome"));
        assertEquals("In progress", result(h.get(IncidentMailAcceptance.REPORTS + "/" + incident, auth("MailSender"))).get("status"));
        assertEquals(1, count("SELECT COUNT(*) FROM os_inbound_mail_receipt WHERE record_id=?", incident));
    }

    private void filters() throws Exception {
        ids = InboundMailAcceptance.setup(h);
        configure("mx.example.test");
        long requests = count("SELECT COUNT(*) FROM os_record WHERE \"table\"='sc_request'");
        String other = "Authentication-Results: mx.example.test; dmarc=pass header.from=elsewhere.test\r\n";
        var cases = new LinkedHashMap<String, String>();
        cases.put("auto_submitted", mail("Auto-Submitted: auto-replied\r\n" + TRUSTED, "sender@example.test", "Away", "Back Monday"));
        cases.put("auto_reply", mail("X-Autoreply: yes\r\n" + TRUSTED, "sender@example.test", "Away", "Back Monday"));
        cases.put("bulk", mail("Precedence: bulk\r\n" + TRUSTED, "sender@example.test", "News", "Digest"));
        cases.put("delivery_report", mail("Return-Path: <>\r\n" + TRUSTED, "sender@example.test", "Notice", "Delivery status"));
        cases.put("system_sender", mail(TRUSTED, "mailer-daemon@example.test", "Failure", "Could not deliver"));
        cases.put("loop", mail(TRUSTED, "help@opensoft.test", "Loop", "Own address"));
        cases.put("sender_domain", mail(other, "sender@elsewhere.test", "Hello", "Outside the domain"));
        cases.put("unknown_sender", mail(TRUSTED, "nobody@example.test", "Hello", "No account"));
        cases.put("empty", mail("Empty", "\n\n-----Original Message-----\nonly quoted"));
        cases.put("too_long", mail("Long", "x".repeat(8001)));
        cases.put("unreadable", mail("Broken", "No parts here").replace("text/plain; charset=UTF-8", "multipart/mixed; boundary=missing"));
        for (var entry : cases.entrySet()) {
            var outcome = raw(entry.getValue());
            assertEquals(Map.of("outcome", "ignored", "reason", entry.getKey(), "duplicate", false), outcome, entry.getKey());
            assertEquals(true, raw(entry.getValue()).get("duplicate"), entry.getKey());
        }
        assertEquals("auto_reply", raw(mail("X-FC-MachineGenerated: true\r\n" + TRUSTED, "sender@example.test", "Away", "Back")).get("reason"));
        assertEquals("auto_reply", raw(mail("X-Autorespond: yes\r\n" + TRUSTED, "sender@example.test", "Away", "Back")).get("reason"));
        assertEquals("system_sender", raw(mail(TRUSTED, "postmaster@example.test", "Failure", "Bounce")).get("reason"));
        String imageOnly = mail("Picture", "").replace("text/plain; charset=UTF-8", "multipart/mixed; boundary=i")
                + "--i\r\nContent-Type: image/png\r\n\r\nxx\r\n--i--\r\n";
        assertEquals("empty", raw(imageOnly).get("reason"));
        String longSender = "l".repeat(250) + "@example.test";
        assertEquals("unknown_sender", raw(mail(TRUSTED, longSender, "Long", "Long address")).get("reason"));
        assertEquals(1, count("SELECT COUNT(*) FROM os_inbound_mail_ignored WHERE sender=?", longSender.substring(0, 254)));
        String subject = mail("Out of Office AutoReply: away", "Back Monday");
        assertEquals("auto_reply", raw(subject).get("reason"));
        String own = mail("Echo", "Our own message").replaceFirst("<[^>]+@mail\\.example\\.test>", "<" + id() + "@openservice.invalid>");
        assertEquals("loop", raw(own).get("reason"));
        String report = mail(TRUSTED, "sender@example.test", "Report", "").replace("text/plain; charset=UTF-8",
                "multipart/report; report-type=delivery-status; boundary=b") + "--b\r\nContent-Type: text/plain\r\n\r\nFailed\r\n--b--\r\n";
        assertEquals("delivery_report", raw(report).get("reason"));
        assertEquals("new", raw(mail("Auto-Submitted: no\r\n" + TRUSTED, "sender@example.test", "Person", "A person wrote this")).get("outcome"));

        // Only a DMARC pass from the configured receiving server's topmost header counts.
        for (String headers : List.of("",
                "Authentication-Results: mx.example.test; dmarc=fail header.from=example.test\r\n",
                "Authentication-Results: other.example.test; dmarc=pass header.from=example.test\r\n",
                "Authentication-Results: mx.example.test; dkim=pass header.d=example.test\r\n",
                "Authentication-Results: mx.example.test; dmarc=pass header.from=evil.test\r\n",
                "Authentication-Results: mx.example.test; dmarc=fail header.from=example.test\r\n" + TRUSTED))
            assertEquals("not_authenticated", raw(mail(headers, "sender@example.test", "Spoof", "Change my laptop")).get("reason"), headers);
        assertEquals(requests + 1, count("SELECT COUNT(*) FROM os_record WHERE \"table\"='sc_request'"), "only the person's message acted");

        var page = result(h.get(InboundMailAcceptance.config(ids[0]), auth("admin")));
        var reasons = objects(page.get("ignored")).stream().map(row -> row.get("reason")).toList();
        assertTrue(reasons.containsAll(cases.keySet()), reasons.toString());
        assertTrue(objects(page.get("ignored")).stream().anyMatch(row -> "nobody@example.test".equals(row.get("sender"))));
        assertTrue(html(h.get("/admin/inbound-mail/" + ids[0], auth("admin"))).contains("not_authenticated"));

        // Ignored entries older than 30 days are removed on the next raw delivery.
        sql("UPDATE os_inbound_mail_ignored SET created_at=? WHERE reason='bulk'", System.currentTimeMillis() - 31L * 86_400_000);
        raw(mail("Precedence: junk\r\n" + TRUSTED, "sender@example.test", "News", "Digest"));
        assertEquals(0, count("SELECT COUNT(*) FROM os_inbound_mail_ignored WHERE mailbox_id=? AND sender='sender@example.test' AND reason='bulk' AND created_at<?",
                ids[0], System.currentTimeMillis() - 30L * 86_400_000));
    }

    private void limits() throws Exception {
        ids = InboundMailAcceptance.setup(h);
        configure("mx.example.test");
        String ok = mail("Hello", "Text");
        assertEquals(415, h.request("POST", path(), ok.getBytes(StandardCharsets.UTF_8), "text/plain", "Bearer " + ids[1]).statusCode());
        assertEquals(415, h.request("POST", path(), ok.getBytes(StandardCharsets.UTF_8), null, "Bearer " + ids[1]).statusCode());
        assertEquals(413, post(mail("Big", "y".repeat(RawInboundMail.MAX_BYTES))).statusCode());
        assertEquals(400, post(ok.replaceFirst("Message-ID: [^\r]+\r\n", "")).statusCode());
        assertEquals(400, post(ok.replaceFirst("From: [^\r]+\r\n", "")).statusCode());
        assertEquals(400, post(ok.replaceFirst("From: [^\r]+\r\n", "From: a@example.test, b@example.test\r\n")).statusCode());
        assertEquals(400, post(ok.replaceFirst("From: [^\r]+\r\n", "From: <<<\r\n")).statusCode());
        // A From without a domain, or an empty group, is not one sender address.
        for (String from : List.of("From: alice\r\n", "From: undisclosed-recipients:;\r\n")) {
            var response = post(ok.replaceFirst("From: [^\r]+\r\n", from));
            assertEquals(400, response.statusCode(), from + html(response));
            assertTrue(html(response).contains("The message needs one From address"), html(response));
        }
        assertEquals(0, count("SELECT COUNT(*) FROM os_inbound_mail_receipt WHERE mailbox_id=?", ids[0]));
        assertEquals(0, count("SELECT COUNT(*) FROM os_inbound_mail_ignored WHERE mailbox_id=?", ids[0]));
        assertEquals(403, h.request("POST", path(), ok.getBytes(StandardCharsets.UTF_8), "message/rfc822", auth("MailGateway")).statusCode());
        assertEquals(401, h.request("POST", path(), ok.getBytes(StandardCharsets.UTF_8), "message/rfc822", null).statusCode());
        assertEquals(401, h.request("POST", path(), ok.getBytes(StandardCharsets.UTF_8), "message/rfc822", "Bearer " + ids[1] + "x").statusCode());
        assertEquals(400, h.request("POST", path() + "?x=y", ok.getBytes(StandardCharsets.UTF_8), "message/rfc822", "Bearer " + ids[1]).statusCode());
        assertEquals(403, h.get(path(), "Bearer " + ids[1]).statusCode(), "the gateway key only posts");
        assertEquals(404, h.request("POST", InboundMailAcceptance.api(Values.id()) + "/raw", ok.getBytes(StandardCharsets.UTF_8), "message/rfc822", "Bearer " + ids[1]).statusCode());

        // The identifier is a host name; leaving it out keeps the saved one.
        var current = object(result(h.get(InboundMailAcceptance.config(ids[0]), auth("admin"))).get("mailbox"));
        for (Object bad : List.of("bad id!", 5, "x".repeat(254))) {
            var settings = InboundMailAcceptance.settings(((Number) current.get("revision")).intValue(), true);
            settings.put("authserv_id", bad);
            assertEquals(400, h.json("POST", InboundMailAcceptance.config(ids[0]), settings, auth("admin")).statusCode(), bad.toString());
        }
        assertEquals(200, h.json("POST", InboundMailAcceptance.config(ids[0]),
                InboundMailAcceptance.settings(((Number) current.get("revision")).intValue(), true), auth("admin")).statusCode());
        assertEquals("mx.example.test", object(result(h.get(InboundMailAcceptance.config(ids[0]), auth("admin"))).get("mailbox")).get("authserv_id"));
        configure("");
        assertEquals(409, post(ok).statusCode());
        configure("mx.example.test");
        var inactive = InboundMailAcceptance.settings(((Number) object(result(h.get(InboundMailAcceptance.config(ids[0]), auth("admin"))).get("mailbox")).get("revision")).intValue(), false);
        assertEquals(200, h.json("POST", InboundMailAcceptance.config(ids[0]), inactive, auth("admin")).statusCode());
        assertEquals(403, post(ok).statusCode(), "an inactive mailbox refuses raw mail");
    }

    /** Only a trailing block of ">" quotes is removed; answers written between quotes are kept. */
    private void inlineAnswers() throws Exception {
        ids = InboundMailAcceptance.setup(h);
        configure("mx.example.test");
        var inline = raw(mail("Printer", "Thanks, answers inline.\n> Which floor?\nThird floor.\n> Which printer?\nThe one by the lifts."));
        assertEquals("Thanks, answers inline.\n> Which floor?\nThird floor.\n> Which printer?\nThe one by the lifts.", request(inline).get("description"));
        assertEquals("Reply", request(raw(mail("Trailing", "Reply\n> old\n>\n\n> older"))).get("description"));
    }

    /** A redelivered accepted message stays a duplicate even after the mailbox settings change. */
    private void redeliveredAfterChange() throws Exception {
        ids = InboundMailAcceptance.setup(h);
        configure("mx.example.test");
        String message = mail("Monitor", "My monitor is dark");
        var first = raw(message);
        assertEquals("new", first.get("outcome"));
        configure("mx2.example.test");
        var again = raw(message);
        assertEquals(true, again.get("duplicate"), again.toString());
        assertEquals(object(first.get("record")).get("sys_id"), object(again.get("record")).get("sys_id"));
        assertEquals(first.get("thread_id"), again.get("thread_id"));
        assertEquals(0, count("SELECT COUNT(*) FROM os_inbound_mail_ignored WHERE mailbox_id=?", ids[0]));
    }
}
