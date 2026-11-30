package ge.opensoft.openservice;

import static ge.opensoft.openservice.Values.*;
import static ge.opensoft.openservice.TypedFields.require;

import java.sql.SQLException;
import java.util.*;
import java.util.regex.Pattern;
import org.apache.commons.codec.digest.DigestUtils;

/** Opted-in employee email for desk questions and resolutions, answered through a trusted inbound mailbox. */
final class IncidentMail {
    private IncidentMail() {}

    private static final Pattern REOPEN = Pattern.compile("please\\s+reopen", Pattern.CASE_INSENSITIVE);

    static Map<String, Object> preference(Store.Db db) throws SQLException {
        if (!"requester".equals(db.viewerRole)) throw new Failure(403, "Employee requester access required");
        var row = db.one("SELECT enabled,revision FROM os_incident_mail_preference WHERE user_id=?", db.viewerId);
        if (row == null) row = map("enabled", 0, "revision", 0);
        var user = db.one("SELECT email,email_verified FROM os_user WHERE user_id=?", db.viewerId);
        row.put("verified_email", user.get("email_verified").equals(1));
        row.put("mailbox", mailbox(db, user.get("email").toString()) != null);
        return row;
    }

    static Map<String, Object> preference(Store.Db db, Object input) throws SQLException {
        if (db.postgres) db.all("SELECT pg_advisory_xact_lock(18439,4)");
        var current = preference(db);
        var body = object(input);
        require(body.keySet().equals(Set.of("revision", "enabled")), "Provide email revision and enabled");
        ProblemInvestigations.revision(body.get("revision"), current.get("revision"));
        require(body.get("enabled") instanceof Boolean, "Choose enabled or disabled");
        db.update(
                "INSERT INTO os_incident_mail_preference(user_id,enabled,revision) VALUES(?,?,?) ON CONFLICT(user_id) DO UPDATE SET enabled=excluded.enabled,revision=excluded.revision",
                db.viewerId, (Boolean) body.get("enabled") ? 1 : 0, ((Number) current.get("revision")).intValue() + 1);
        SecurityEvents.record(db, db.viewerId, db.viewerId, "incident.email_preference", map("enabled", body.get("enabled")));
        return preference(db);
    }

    private static Map<String, Object> mailbox(Store.Db db, String email) throws SQLException {
        return db.one(
                "SELECT mailbox_id,address FROM os_inbound_mailbox WHERE active=1 AND sender_domain=? ORDER BY address LIMIT 1",
                email.substring(email.lastIndexOf('@') + 1).toLowerCase(Locale.ROOT));
    }

    /** Record intent only; the delivery worker decides eligibility when it queues the message. */
    static void offer(Store.Db db, Object incident, Object user, String kind, long now) throws SQLException {
        if (db.count("SELECT COUNT(*) FROM os_incident_mail_preference WHERE user_id=? AND enabled=1", user) == 0) return;
        db.update(
                "INSERT INTO os_incident_mail(mail_id,incident_id,user_id,kind,state,job_id,thread_id,created_at) VALUES(?,?,?,?,'pending','','',?)",
                id(), incident, user, kind, now);
    }

    static void resolved(Store.Db db, Object incident, long now) throws SQLException {
        var report = db.one("SELECT reporter FROM os_reported_incident WHERE incident_id=?", incident);
        if (report != null) offer(db, incident, report.get("reporter"), "resolution", now);
    }

    /** The current public content for this message, or null when the employee can no longer receive it. */
    private static Map<String, Object> content(Store.Db db, Map<String, Object> mail) throws SQLException {
        var user = db.one(
                "SELECT u.user_id,u.name,u.email FROM os_user u JOIN os_incident_mail_preference p ON p.user_id=u.user_id WHERE u.user_id=? AND p.enabled=1 AND u.active=1 AND u.role='requester' AND u.email_verified=1 AND u.password_reset_required=0 AND u.api_only=0",
                mail.get("user_id"));
        if (user == null) return null;
        var box = mailbox(db, user.get("email").toString());
        if (box == null) return null;
        String id = mail.get("incident_id").toString(), viewer = db.viewerId, role = db.viewerRole;
        try {
            db.viewerId = user.get("user_id").toString();
            db.viewerRole = "requester";
            var receipt = EmployeeIncidents.detail(db, id);
            boolean question = mail.get("kind").equals("question");
            if (question ? db.count("SELECT COUNT(*) FROM os_caller_request WHERE incident_id=? AND reporter=? AND answered=0", id, db.viewerId) == 0
                            || !Boolean.TRUE.equals(receipt.get("can_reply"))
                    : !Boolean.TRUE.equals(receipt.get("can_decide"))) return null;
            // Only the newest public entry, and only when the desk wrote it; an older desk message would be stale.
            var replies = objects(receipt.get("replies"));
            var last = replies.isEmpty() ? null : replies.getLast();
            String body = last == null || user.get("name").equals(last.get("author")) ? "" : last.get("body").toString();
            var payload = map("type", "incident", "kind", mail.get("kind"), "mail_id", mail.get("mail_id"), "email", user.get("email"),
                    "number", receipt.get("number"), "body", body, "path", "/reported-incidents/" + id,
                    "reply_to", box.get("address"), "mailbox_id", box.get("mailbox_id"));
            // The offered decisions are content: a change before transport cancels the message.
            if (!question) {
                payload.put("can_accept", receipt.get("can_accept"));
                payload.put("can_reopen", receipt.get("can_reopen"));
            }
            return payload;
        } catch (Failure hidden) {
            return null;
        } finally {
            db.viewerId = viewer;
            db.viewerRole = role;
        }
    }

    static void queue(Store store, Store.Db db, long now) throws Exception {
        // The outbox lock serializes overlapping workers, so the second sees the mail already queued.
        if (db.postgres) db.all("SELECT pg_advisory_xact_lock(18439,6)");
        for (var mail : db.all("SELECT * FROM os_incident_mail WHERE state='pending' ORDER BY created_at,mail_id LIMIT 25")) {
            var payload = content(db, mail);
            if (payload == null) {
                db.update("UPDATE os_incident_mail SET state='skipped' WHERE mail_id=?", mail.get("mail_id"));
                continue;
            }
            var thread = db.one(
                    "SELECT thread_id FROM os_inbound_mail_thread WHERE mailbox_id=? AND sender_id=? AND record_id=?",
                    payload.get("mailbox_id"), mail.get("user_id"), mail.get("incident_id"));
            String reference = thread == null ? id() : thread.get("thread_id").toString();
            if (thread == null)
                db.update("INSERT INTO os_inbound_mail_thread(thread_id,mailbox_id,sender_id,record_id,created) VALUES(?,?,?,?,?)",
                        reference, payload.get("mailbox_id"), mail.get("user_id"), mail.get("incident_id"), now());
            payload.put("thread_id", reference);
            String job = Outbox.enqueue(db, store.secret, "email.incident", mail.get("mail_id").toString(), payload, now + 604800000L);
            db.update("UPDATE os_incident_mail SET state='queued',job_id=?,thread_id=? WHERE mail_id=?", job, reference, mail.get("mail_id"));
        }
    }

    /** Recheck immediately before transport; any change of eligibility or content cancels the message. */
    static boolean valid(Store.Db db, Map<String, Object> payload) throws SQLException {
        var mail = db.one("SELECT * FROM os_incident_mail WHERE mail_id=?", payload.get("mail_id"));
        if (mail == null) return false;
        var current = content(db, mail);
        if (current == null) return false;
        current.put("thread_id", mail.get("thread_id"));
        // Resolution jobs queued before the decision keys existed offered both decisions.
        var expected = new HashMap<>(payload);
        if (!"question".equals(payload.get("kind"))) {
            expected.putIfAbsent("can_accept", true);
            expected.putIfAbsent("can_reopen", true);
        }
        return current.equals(expected);
    }

    static String subject(Map<String, Object> payload) {
        return (payload.get("kind").equals("question") ? "Information requested for " : "Resolved: ")
                + payload.get("number") + " [ref:" + payload.get("thread_id") + "]";
    }

    static String text(String base, Map<String, Object> payload) {
        String link = base + payload.get("path");
        return payload.get("kind").equals("question")
                ? "The service desk needs information:\n\n" + payload.get("body") + "\n\nReply to this email to answer, or open your report:\n" + link
                : "The service desk resolved your report.\n\n"
                        + (payload.get("body").equals("") ? "" : "Latest public update:\n" + payload.get("body") + "\n\n")
                        + (!Boolean.FALSE.equals(payload.get("can_reopen")) ? "If the problem continues, reply with \"Please reopen\" in the subject. " : "")
                        + (!Boolean.FALSE.equals(payload.get("can_accept")) ? "To accept the resolution, open your report:\n" : "Open your report:\n") + link;
    }

    /** Apply a verified reply as the reporting employee, using the same operations as the portal. */
    static String reply(Store.Db db, String incident, Map<String, Object> user, String subject, String text, String delivery)
            throws SQLException {
        if (db.count("SELECT COUNT(*) FROM os_reported_incident WHERE incident_id=? AND reporter=?", incident, user.get("user_id")) == 0)
            throw new Failure(404, "Mail thread not found");
        var receipt = EmployeeIncidents.detail(db, incident);
        String name = user.get("name").toString(),
                state = Objects.toString(object(db.one("SELECT data FROM os_record WHERE sys_id=?", incident).get("data")).get("state"));
        boolean reopen = REOPEN.matcher(subject).find();
        if (reopen && state.equals("6")) {
            EmployeeIncidents.decide(db, incident, name, map("operation", "reopen", "revision", receipt.get("revision"), "message", text));
            return incident;
        }
        if (reopen && state.equals("7"))
            return IncidentClosure.followup(db, incident, name, map("operation", "followup", "revision", receipt.get("revision"),
                    "short_description", receipt.get("summary"), "description", text)).get("incident_id").toString();
        if (state.equals("7"))
            throw new Failure(409, "This incident is closed. Reply with \"Please reopen\" in the subject to report it again.");
        EmployeeIncidents.reply(db, incident, name, map("body", text, "key", DigestUtils.sha256Hex(delivery).substring(0, 32)));
        return incident;
    }
}
