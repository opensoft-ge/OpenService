package ge.opensoft.openservice;

import static ge.opensoft.openservice.TypedFields.require;
import static ge.opensoft.openservice.Values.*;

import java.sql.SQLException;
import java.time.Instant;
import java.util.*;

/** Scheduled, human-authored briefings. Notices contain no incident or briefing content; opted-in schedules also email it. */
final class MajorBriefings {
    private MajorBriefings() {}

    static List<Map<String,Object>> plans(Store.Db db, String incident, boolean command) throws SQLException {
        if (!command) return List.of();
        var rows = db.all("SELECT * FROM os_briefing WHERE incident_id=? ORDER BY due_at,id",incident);
        for (var row : rows) {
            long due = ((Number) row.get("due_at")).longValue();
            row.put("due_utc", Instant.ofEpochMilli(due).toString());
            row.put("due", "active".equals(row.get("state")) && due <= System.currentTimeMillis());
            row.put("recipients", recipients(db,row.get("id")));
        }
        return rows;
    }

    private static List<Map<String,Object>> recipients(Store.Db db, Object briefing) throws SQLException {
        return db.all("SELECT r.user_id,COALESCE(u.name,'Unavailable account') AS name FROM os_brief_recipient r LEFT JOIN os_user u ON u.user_id=r.user_id WHERE r.briefing=? ORDER BY name,r.user_id",briefing);
    }

    static List<Map<String,Object>> history(Store.Db db, String incident, boolean command) throws SQLException {
        var rows = db.all("SELECT e.id,e.message,e.sent_at,e.author,b.title FROM os_brief_edition e JOIN os_briefing b ON b.id=e.briefing WHERE b.incident_id=? AND (?=1 OR EXISTS (SELECT 1 FROM os_brief_delivery d WHERE d.edition=e.id AND d.user_id=? AND d.outcome='delivered')) ORDER BY e.sent_at DESC,e.id DESC LIMIT 100",incident,command ? 1 : 0,db.viewerId);
        for (var row : rows) {
            row.put("sent_utc",Instant.ofEpochMilli(((Number)row.get("sent_at")).longValue()).toString());
            if (command) {
                var delivery = db.all("SELECT d.user_id,d.recipient,d.outcome,d.email,o.state FROM os_brief_delivery d LEFT JOIN os_outbox o ON o.job_id=d.job_id WHERE d.edition=? ORDER BY d.recipient",row.get("id"));
                for (var item : delivery) item.put("email",email(item.get("email"),item.remove("state")));
                row.put("delivery",delivery);
            }
        }
        return rows;
    }

    static void change(Store.Db db, String incident, String action, Map<String,Object> body, long now) throws SQLException {
        if ("schedule".equals(action)) {
            schedule(db,incident,body,now);
            return;
        }
        if ("resend".equals(action)) {
            resend(db,incident,body);
            return;
        }
        String id = WorkJobs.text(body.get("briefing_id"),32);
        var plan = db.one("SELECT * FROM os_briefing WHERE id=? AND incident_id=? AND state='active'",id,incident);
        if (plan == null) throw new Failure(404,"Active briefing unavailable");
        switch (action) {
            case "snooze" -> db.update("UPDATE os_briefing SET due_at=?,reminded=0 WHERE id=?",now+minutes(body,"due_minutes",1)*60000L,id);
            case "cancel" -> db.update("UPDATE os_briefing SET state='cancelled' WHERE id=?",id);
            default -> send(db,incident,plan,WorkJobs.text(body.get("message"),4000),now);
        }
    }

    private static int minutes(Map<String,Object> body, String key, int minimum) {
        return Service.number(Objects.toString(body.get(key),""),minimum,10080);
    }

    private static void schedule(Store.Db db, String incident, Map<String,Object> body, long now) throws SQLException {
        require(db.count("SELECT COUNT(*) FROM os_briefing WHERE incident_id=?",incident)<100,"Maximum 100 briefings per incident");
        String title = WorkJobs.text(body.get("title"),160);
        String[] names = WorkJobs.text(body.get("recipients"),2000).split("[,\\n]",-1);
        require(names.length<=20,"Choose up to 20 staff recipients");
        var audience = new LinkedHashSet<String>();
        for (String name : names) {
            // Reuse the workbench's current staff and incident visibility check, retaining stable IDs.
            require(audience.add(MajorIncidents.commander(db,name.strip(),incident)),"Choose each recipient once");
        }
        String id = Values.id();
        Object email = body.getOrDefault("email",false);
        require(email instanceof Boolean || "true".equals(email) || "false".equals(email),"Choose whether to email recipients");
        boolean emailed = email.toString().equals("true");
        if (emailed && !db.emailDelivery) throw new Failure(409,"Email delivery is not enabled");
        db.update("INSERT INTO os_briefing(id,incident_id,title,due_at,repeat_minutes,state,email) VALUES(?,?,?,?,?,'active',?)",
                id,incident,title,now+minutes(body,"due_minutes",0)*60000L,minutes(body,"repeat_minutes",0),emailed ? 1 : 0);
        for (String user : audience)
            db.update("INSERT INTO os_brief_recipient(briefing,user_id) VALUES(?,?)",id,user);
    }

    private static void send(Store.Db db, String incident, Map<String,Object> plan, String message, long now) throws SQLException {
        String edition = Values.id();
        db.update("INSERT INTO os_brief_edition(id,briefing,message,sent_at,author) VALUES(?,?,?,?,?)",
                edition,plan.get("id"),message,now,Service.account(db,db.viewerId).get("name"));
        for (var recipient : recipients(db,plan.get("id"))) {
            String outcome = notify(db,incident,recipient.get("user_id"),"A stakeholder briefing is available.");
            // Email follows only an inbox delivery the recipient could open; the worker rechecks before transport.
            String email = ((Number)plan.get("email")).intValue()==0 ? "" : outcome.equals("delivered") ? "pending" : "skipped";
            db.update("INSERT INTO os_brief_delivery(edition,user_id,recipient,outcome,email) VALUES(?,?,?,?,?)",
                    edition,recipient.get("user_id"),recipient.get("name"),outcome,email);
        }
        long repeat = ((Number)plan.get("repeat_minutes")).longValue();
        db.update("UPDATE os_briefing SET state=?,due_at=?,reminded=0 WHERE id=?",
                repeat==0 ? "completed" : "active",now+repeat*60000L,plan.get("id"));
    }

    private static String notify(Store.Db db, String incident, Object user, String message) throws SQLException {
        var account = db.one("SELECT role,notifications FROM os_user WHERE user_id=? AND active=1 AND password_reset_required=0",user);
        if (account==null) return "unavailable";
        String previousId=db.viewerId, previousRole=db.viewerRole;
        try {
            db.viewerId=user.toString();
            db.viewerRole=account.get("role").toString();
            try {
                WorkTasks.record(db,"incident",incident);
            } catch (Failure denied) {
                return "unavailable";
            }
            if (((Number)account.get("notifications")).intValue()==0) return "disabled";
            String id=Values.id();
            db.update("INSERT INTO os_notice(notice_id,user_id,message,created_at) VALUES(?,?,?,?)",id,user,message,System.currentTimeMillis());
            NoticeTargets.attach(db,id,"briefing",incident);
            return "delivered";
        } finally {
            db.viewerId=previousId;
            db.viewerRole=previousRole;
        }
    }

    /** The commander-visible email state; a queued job reports its outbox state, or "retained" once retention removed it. */
    private static String email(Object stored, Object job) {
        return !"queued".equals(stored) ? stored.toString() : job == null ? "retained" : job.toString();
    }

    private static void resend(Store.Db db, String incident, Map<String,Object> body) throws SQLException {
        if (!db.emailDelivery) throw new Failure(409,"Email delivery is not enabled");
        String edition = WorkJobs.text(body.get("edition_id"),32), user = WorkJobs.text(body.get("user_id"),32);
        var row = db.one("SELECT d.outcome,d.email,d.job_id,o.state FROM os_brief_delivery d JOIN os_brief_edition e ON e.id=d.edition JOIN os_briefing b ON b.id=e.briefing LEFT JOIN os_outbox o ON o.job_id=d.job_id WHERE d.edition=? AND d.user_id=? AND b.incident_id=?",edition,user,incident);
        if (row == null) throw new Failure(404,"Briefing delivery unavailable");
        // Email follows the inbox notice, so an edition the recipient's inbox never received is not emailed either.
        if (!"delivered".equals(row.get("outcome")) || !Set.of("skipped","failed","cancelled").contains(email(row.get("email"),row.get("state"))))
            throw new Failure(409,"Only a skipped, failed or cancelled email for a delivered inbox notice can be sent again");
        // A failed job could still be retried from the delivery queue; supersede it so one recipient never gets two copies.
        db.update("UPDATE os_outbox SET state='cancelled',envelope='',lease='',error='SUPERSEDED' WHERE job_id=? AND state='failed'",row.get("job_id"));
        db.update("UPDATE os_brief_delivery SET email='pending',job_id='' WHERE edition=? AND user_id=?",edition,user);
    }

    /** Current email content for one recipient, or null when that person can no longer receive it. */
    private static Map<String,Object> content(Store.Db db, Map<String,Object> row) throws SQLException {
        var account = db.one("SELECT email,role FROM os_user WHERE user_id=? AND active=1 AND password_reset_required=0 AND notifications=1 AND email_verified=1 AND api_only=0 AND role IN ('admin','agent')",row.get("user_id"));
        if (account == null) return null;
        String incident = row.get("incident_id").toString(), previousId = db.viewerId, previousRole = db.viewerRole;
        try {
            db.viewerId = row.get("user_id").toString();
            db.viewerRole = account.get("role").toString();
            var record = WorkTasks.record(db,"incident",incident);
            return map("type","briefing","edition",row.get("edition"),"user_id",row.get("user_id"),"email",account.get("email"),
                    "number",object(record.get("data")).get("number"),"title",row.get("title"),"message",row.get("message"),
                    "path","/record/incident/"+incident+"/major#briefings");
        } catch (Failure denied) {
            return null;
        } finally {
            db.viewerId = previousId;
            db.viewerRole = previousRole;
        }
    }

    private static final String PENDING = "SELECT d.edition,d.user_id,e.message,b.title,b.incident_id FROM os_brief_delivery d JOIN os_brief_edition e ON e.id=d.edition JOIN os_briefing b ON b.id=e.briefing WHERE ";

    static void queue(Store store, Store.Db db, long now) throws Exception {
        // The outbox lock serializes overlapping workers, so the second sees the row already queued.
        if (db.postgres) db.all("SELECT pg_advisory_xact_lock(18439,6)");
        for (var row : db.all(PENDING+"d.email='pending' ORDER BY e.sent_at,d.edition,d.user_id LIMIT 25")) {
            var payload = content(db,row);
            String job = payload == null ? "" : Outbox.enqueue(db,store.secret,"email.briefing",Values.id(),payload,now+86400000L);
            db.update("UPDATE os_brief_delivery SET email=?,job_id=? WHERE edition=? AND user_id=?",
                    job.isEmpty() ? "skipped" : "queued",job,row.get("edition"),row.get("user_id"));
        }
    }

    /** Recheck immediately before transport; a change of account, address, access or a resend cancels the message. */
    static boolean valid(Store.Db db, Map<String,Object> payload) throws SQLException {
        var row = db.one(PENDING+"d.email='queued' AND d.edition=? AND d.user_id=?",payload.get("edition"),payload.get("user_id"));
        return row != null && payload.equals(content(db,row));
    }

    static String subject(Map<String,Object> payload) {
        return "Major incident " + payload.get("number") + ": " + payload.get("title");
    }

    static String text(String base, Map<String,Object> payload) {
        return payload.get("message") + "\n\nOpen the major incident briefing:\n" + base + payload.get("path");
    }

    static void remind(Store.Db db, long now) throws SQLException {
        EnterpriseData.lock(db);
        for (var plan : db.all("SELECT b.id,b.incident_id,m.commander_id FROM os_briefing b JOIN os_major_incident m ON m.incident_id=b.incident_id WHERE m.status='declared' AND b.state='active' AND b.reminded=0 AND b.due_at<=? ORDER BY b.due_at,b.id LIMIT 100",now)) {
            notify(db,plan.get("incident_id").toString(),plan.get("commander_id"),"A scheduled stakeholder briefing is due.");
            db.update("UPDATE os_briefing SET reminded=1 WHERE id=?",plan.get("id"));
        }
    }

    static void handoff(Store.Db db,String incident) throws SQLException {
        db.update("UPDATE os_briefing SET reminded=0 WHERE incident_id=? AND state='active'",incident);
    }

    static void stop(Store.Db db,String incident) throws SQLException {
        db.update("UPDATE os_briefing SET state='stopped' WHERE incident_id=? AND state='active'",incident);
    }
}
