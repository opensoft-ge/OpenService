package ge.opensoft.openservice;

import static ge.opensoft.openservice.TypedFields.require;
import static ge.opensoft.openservice.Values.*;

import jakarta.mail.Address;
import jakarta.mail.MessagingException;
import jakarta.mail.Multipart;
import jakarta.mail.Part;
import jakarta.mail.Session;
import jakarta.mail.internet.InternetAddress;
import jakarta.mail.internet.MimeMessage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.sql.SQLException;
import java.util.*;
import java.util.regex.Pattern;
import org.apache.commons.codec.digest.DigestUtils;

/** Classifies one raw RFC 5322 message for a mailbox and hands actionable mail to the inbound mailbox. */
final class RawInboundMail {
    private RawInboundMail() {}

    static final int MAX_BYTES = 1024 * 1024;
    private static final Pattern WATERMARK = Pattern.compile("\\[ref:([0-9a-f]{32})\\]");
    private static final Pattern OWN_ID = Pattern.compile("<([0-9a-f]{32})@openservice\\.invalid>");
    private static final Pattern FORWARD = Pattern.compile("^(?:fw|fwd):\\s", Pattern.CASE_INSENSITIVE);
    private static final Pattern REPLY = Pattern.compile("^(?:re|aw|r):\\s", Pattern.CASE_INSENSITIVE);
    private static final Pattern FROM_MARKER = Pattern.compile("(?m)^\\s*From:");
    // Brazil glide.pop3.reply_separators defaults, plus the "On ... wrote:" line most clients add.
    private static final Pattern SEPARATOR = Pattern.compile(
            "\\n\\n-----Original Message-----|\\n\\n _____ \\n\\nFrom:|\\n\\nOn [^\\n]{1,200}wrote:\\s*\\n");
    private static final List<String> IGNORED_SUBJECTS =
            List.of("out of office autoreply", "undeliverable:", "delivery failure:", "returned mail:", "autoreply");

    static Map<String, Object> receive(Store.Db db, Map<String, Object> caller, String id, String type, byte[] bytes)
            throws Exception {
        var mailbox = InboundMail.authorize(db, caller, id);
        cleanup(db);
        if (type == null || !type.toLowerCase(Locale.ROOT).startsWith("message/rfc822"))
            throw new Failure(415, "Send the message as message/rfc822");
        if (bytes.length > MAX_BYTES) throw new Failure(413, "Inbound messages are limited to 1 MiB");
        String authserv = mailbox.get("authserv_id").toString();
        if (authserv.isEmpty())
            throw new Failure(409, "Set the receiving server's Authentication-Results identifier before sending raw mail");
        MimeMessage message;
        String messageId, sender;
        try {
            message = new MimeMessage(Session.getInstance(new Properties()), new ByteArrayInputStream(bytes));
            messageId = Objects.toString(message.getMessageID(), "").strip();
            Address[] from = message.getFrom();
            require(from != null && from.length == 1, "The message needs one From address");
            sender = ((InternetAddress) from[0]).getAddress().toLowerCase(Locale.ROOT);
            require(sender.contains("@"), "The message needs one From address");
        } catch (MessagingException malformed) {
            throw new Failure(400, "The message could not be read as RFC 5322 mail");
        }
        require(!messageId.isEmpty(), "The message needs a Message-ID header");
        // A stable delivery key, so a redelivered message is recognised.
        String delivery = "mid-" + DigestUtils.sha256Hex(messageId);
        var ignored = db.one("SELECT reason FROM os_inbound_mail_ignored WHERE mailbox_id=? AND delivery_id=?", id, delivery);
        if (ignored != null) return map("outcome", "ignored", "reason", ignored.get("reason"), "duplicate", true);
        // A message that already acted stays a duplicate even after the mailbox settings change, so it is not classified again.
        var receipt = db.one("SELECT r.*,u.user_id FROM os_inbound_mail_receipt r JOIN os_user u ON u.user_id=r.sender_id WHERE r.mailbox_id=?"
                + " AND r.delivery_id=? AND LOWER(u.email)=? AND u.active=1 AND u.email_verified=1 AND u.role='requester'"
                + " AND u.password_reset_required=0 AND u.api_only=0", id, delivery, sender);
        String reason = receipt == null ? ignore(message, messageId, sender, mailbox, authserv) : null;
        String subject = Objects.toString(message.getSubject(), "").strip();
        String raw = "";
        if (reason == null)
            try {
                raw = Objects.toString(text(message), "").replace("\r\n", "\n").replace("\0", "");
            } catch (MessagingException | IOException unreadable) {
                reason = "unreadable";
            }
        // A forward needs both the subject prefix and the forwarded "From:" block, and wins over any thread reference.
        boolean forward = FORWARD.matcher(subject).find() && FROM_MARKER.matcher(raw).find();
        String text = forward ? raw.strip() : reply(raw);
        if (reason == null && text.isEmpty()) reason = "empty";
        if (reason == null && text.length() > 8000) reason = "too_long";
        Map<String, Object> user = receipt;
        if (reason == null && receipt == null) {
            var users = db.all("SELECT user_id FROM os_user WHERE LOWER(email)=? AND active=1 AND email_verified=1 AND role='requester'"
                    + " AND password_reset_required=0 AND api_only=0", sender);
            if (users.size() != 1) reason = "unknown_sender";
            else user = users.getFirst();
        }
        if (reason != null) return ignored(db, id, delivery, reason, sender);
        String thread = forward ? "" : thread(db, message, subject, text, id, user.get("user_id").toString());
        if (subject.isEmpty()) subject = "Email request";
        var result = receipt != null ? InboundMail.duplicate(db, receipt) : InboundMail.submit(db, caller, id, map(
                "delivery_id", delivery, "recipient", mailbox.get("address"),
                "sender", sender, "sender_verified", true, "subject", subject.length() > 160 ? subject.substring(0, 160) : subject,
                "text", text, "thread_id", thread));
        result.put("outcome", forward ? "forward" : thread.isEmpty() ? "new" : "reply");
        return result;
    }

    /** Returns why the message must not act, or null when it may. */
    private static String ignore(MimeMessage message, String messageId, String sender, Map<String, Object> mailbox, String authserv)
            throws MessagingException {
        if (OWN_ID.matcher(messageId).matches() || sender.equals(mailbox.get("address"))) return "loop";
        String auto = header(message, "Auto-Submitted");
        if (auto != null && !auto.equalsIgnoreCase("no")) return "auto_submitted";
        if ("true".equalsIgnoreCase(header(message, "X-FC-MachineGenerated")) || header(message, "X-Autoreply") != null
                || header(message, "X-Autorespond") != null) return "auto_reply";
        if (Set.of("bulk", "junk", "list", "auto_reply").contains(Objects.toString(header(message, "Precedence"), "").toLowerCase(Locale.ROOT)))
            return "bulk";
        if (message.isMimeType("multipart/report") || "<>".equals(header(message, "Return-Path"))) return "delivery_report";
        String local = sender.substring(0, sender.indexOf('@'));
        if (local.equals("mailer-daemon") || local.equals("postmaster")) return "system_sender";
        String subject = Objects.toString(message.getSubject(), "").toLowerCase(Locale.ROOT);
        if (IGNORED_SUBJECTS.stream().anyMatch(subject::startsWith)) return "auto_reply";
        String domain = sender.substring(sender.indexOf('@') + 1);
        if (!domain.equals(mailbox.get("sender_domain"))) return "sender_domain";
        return authenticated(message.getHeader("Authentication-Results"), authserv, domain) ? null : "not_authenticated";
    }

    /**
     * Trusts only the topmost Authentication-Results header, which the receiving server adds,
     * and requires a DMARC pass for the From domain under the configured server identifier.
     */
    static boolean authenticated(String[] headers, String authserv, String domain) {
        if (headers == null) return false;
        String[] parts = headers[0].replaceAll("\\(.*?\\)", " ").split(";");
        String server = parts[0].strip().split("\\s+")[0];
        if (!server.equalsIgnoreCase(authserv)) return false;
        for (int i = 1; i < parts.length; i++) {
            var tokens = Arrays.asList(parts[i].strip().toLowerCase(Locale.ROOT).split("\\s+"));
            if (tokens.contains("dmarc=pass") && tokens.contains("header.from=" + domain)) return true;
        }
        return false;
    }

    private static String header(MimeMessage message, String name) throws MessagingException {
        String value = message.getHeader(name, ",");
        return value == null ? null : value.strip();
    }

    /** The reply text, cut at the first reply separator. */
    private static String reply(String text) {
        var separator = SEPARATOR.matcher(text);
        if (separator.find()) text = text.substring(0, separator.start());
        // Clients that quote with ">" put the quote after the reply; quotes with answers between them are kept, as is the first line.
        var lines = text.split("\n");
        int keep = lines.length;
        while (keep > 1 && (lines[keep - 1].isBlank() || lines[keep - 1].startsWith(">"))) keep--;
        return String.join("\n", Arrays.asList(lines).subList(0, keep)).strip();
    }

    private static String text(Part part) throws MessagingException, IOException {
        if (part.isMimeType("text/plain")) return part.getContent().toString();
        if (part.isMimeType("multipart/*")) {
            var multipart = (Multipart) part.getContent();
            String html = null;
            for (int i = 0; i < multipart.getCount(); i++) {
                var child = multipart.getBodyPart(i);
                if (Part.ATTACHMENT.equalsIgnoreCase(child.getDisposition())) continue;
                if (child.isMimeType("text/html")) {
                    if (html == null) html = text(child);
                    continue;
                }
                String found = text(child);
                if (found != null) return found;
            }
            return html;
        }
        if (part.isMimeType("text/html"))
            // shortcut: tag stripping, not full HTML rendering; plain-text parts are preferred whenever present.
            return part.getContent().toString().replaceAll("(?i)<br\\s*/?>|</p>", "\n").replaceAll("(?s)<[^>]*>", "")
                    .replace("&nbsp;", " ").replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&amp;", "&");
        return null;
    }

    /** Finds the sender's own thread: watermark first, then In-Reply-To, then a reply prefix with a record number. */
    private static String thread(Store.Db db, MimeMessage message, String subject, String text, String mailbox, String sender)
            throws Exception {
        var candidates = new ArrayList<String>();
        var inSubject = WATERMARK.matcher(subject);
        if (inSubject.find()) candidates.add(inSubject.group(1));
        var inBody = WATERMARK.matcher(text);
        String last = null;
        while (inBody.find()) last = inBody.group(1);
        if (last != null) candidates.add(last);
        for (String name : List.of("In-Reply-To", "References")) {
            var own = OWN_ID.matcher(Objects.toString(header(message, name), ""));
            while (own.find()) {
                var mail = db.one("SELECT thread_id FROM os_incident_mail WHERE job_id=? AND thread_id<>''", own.group(1));
                if (mail != null) candidates.add(mail.get("thread_id").toString());
            }
        }
        for (String candidate : candidates)
            if (db.one("SELECT thread_id FROM os_inbound_mail_thread WHERE thread_id=? AND mailbox_id=? AND sender_id=?",
                    candidate, mailbox, sender) != null) return candidate;
        if (REPLY.matcher(subject).find())
            for (var row : db.all("SELECT t.thread_id," + (db.postgres ? "r.data->>'number'" : "json_extract(r.data,'$.number')")
                    + " AS number FROM os_inbound_mail_thread t JOIN os_record r ON r.sys_id=t.record_id"
                    + " WHERE t.mailbox_id=? AND t.sender_id=? ORDER BY t.created DESC", mailbox, sender)) {
                // The record number must appear as its own word in the subject.
                if (Arrays.asList(subject.split("\\s+")).contains(Objects.toString(row.get("number"))))
                    return row.get("thread_id").toString();
            }
        return "";
    }

    /** Ignored-message evidence is kept for 30 days. */
    static void cleanup(Store.Db db) throws SQLException {
        db.update("DELETE FROM os_inbound_mail_ignored WHERE created_at<?", System.currentTimeMillis() - 30L * 86_400_000);
    }

    private static Map<String, Object> ignored(Store.Db db, String mailbox, String delivery, String reason, String sender)
            throws SQLException {
        long now = System.currentTimeMillis();
        db.update("INSERT INTO os_inbound_mail_ignored(mailbox_id,delivery_id,reason,sender,created_at) VALUES(?,?,?,?,?) ON CONFLICT DO NOTHING",
                mailbox, delivery, reason, sender.length() > 254 ? sender.substring(0, 254) : sender, now);
        return map("outcome", "ignored", "reason", reason, "duplicate", false);
    }
}
