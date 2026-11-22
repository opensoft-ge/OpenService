package ge.opensoft.openservice;

import static ge.opensoft.openservice.TypedFields.require;
import static ge.opensoft.openservice.Values.*;

import java.sql.SQLException;
import java.time.Instant;
import java.util.*;

/** Scheduled, human-authored briefings. Notices contain no incident or briefing content. */
final class MajorBriefings {
    private MajorBriefings() {}

    static List<Map<String,Object>> plans(Store.Db db, String incident, boolean command) throws SQLException {
        if (!command) return List.of();
        var rows = db.all("SELECT * FROM os_briefing WHERE incident_id=? ORDER BY due_at,id",incident);
        for (var row : rows) {
            long due = ((Number) row.get("due_at")).longValue();
            row.put("due_utc", Instant.ofEpochMilli(due).toString());
            row.put("due", due <= System.currentTimeMillis());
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
            if (command) row.put("delivery",db.all("SELECT recipient,outcome FROM os_brief_delivery WHERE edition=? ORDER BY recipient",row.get("id")));
        }
        return rows;
    }

    static void change(Store.Db db, String incident, String action, Map<String,Object> body, long now) throws SQLException {
        if ("schedule".equals(action)) {
            schedule(db,incident,body,now);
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
        db.update("INSERT INTO os_briefing(id,incident_id,title,due_at,repeat_minutes,state) VALUES(?,?,?,?,?,'active')",
                id,incident,title,now+minutes(body,"due_minutes",0)*60000L,minutes(body,"repeat_minutes",0));
        for (String user : audience)
            db.update("INSERT INTO os_brief_recipient(briefing,user_id) VALUES(?,?)",id,user);
    }

    private static void send(Store.Db db, String incident, Map<String,Object> plan, String message, long now) throws SQLException {
        String edition = Values.id();
        db.update("INSERT INTO os_brief_edition(id,briefing,message,sent_at,author) VALUES(?,?,?,?,?)",
                edition,plan.get("id"),message,now,Service.account(db,db.viewerId).get("name"));
        for (var recipient : recipients(db,plan.get("id"))) {
            String outcome = notify(db,incident,recipient.get("user_id"),"A stakeholder briefing is available.");
            db.update("INSERT INTO os_brief_delivery(edition,user_id,recipient,outcome) VALUES(?,?,?,?)",
                    edition,recipient.get("user_id"),recipient.get("name"),outcome);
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
