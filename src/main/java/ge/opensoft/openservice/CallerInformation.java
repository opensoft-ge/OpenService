package ge.opensoft.openservice;

import static ge.opensoft.openservice.Values.*;

import java.sql.SQLException;
import java.time.Instant;
import java.util.*;

/** An ordinary incident can wait on its reporter with a finite, durable reminder schedule. */
final class CallerInformation {
    private CallerInformation() {}

    static Map<String, Object> page(Store.Db db, String id, Map<String, Object> incident)
            throws SQLException {
        if (!FieldAccess.allowed(db, Service.schema(db, "incident"), "comments"))
            return map("can_ask", false, "plan", null);
        var plan =
                db.one(
                        "SELECT attempts,max_attempts,answered,next_at,problem FROM"
                                + " os_caller_request WHERE incident_id=?",
                        id);
        if (plan != null)
            plan.put(
                    "next_check",
                    Instant.ofEpochMilli(((Number) plan.get("next_at")).longValue()).toString());
        boolean canAsk = false;
        if ("2".equals(incident.get("state"))) {
            try {
                checkStaff(db, id);
                var def = Service.schema(db, "incident");
                if (((List<?>) object(def.get("flow")).getOrDefault("2", List.of()))
                        .contains("3")) {
                    TypedFields.transition(def, "3", db.viewerRole);
                    recipient(db, id);
                    canAsk = true;
                }
            } catch (Failure unavailable) {
                // The desk can still view the incident under its existing read access.
            }
        }
        return map("can_ask", canAsk, "plan", plan);
    }

    private static void checkStaff(Store.Db db, String id) throws SQLException {
        var def = Service.schema(db, "incident");
        RecordPolicy.require(def, "update", db.viewerRole);
        var writes = map("state", "3", "comments", "Request for caller information");
        FieldAccess.writing(db, def, writes);
        TypedFields.writing(def, map(), writes, db.viewerRole);
        if (IncidentFamilies.major(db, id)
                || db.count(
                                "SELECT COUNT(*) FROM os_incident_family WHERE parent_id=? OR"
                                        + " child_id=?",
                                id,
                                id)
                        > 0)
            throw new Failure(409, "Caller reminders require a standalone ordinary incident");
    }

    private static String recipient(Store.Db db, String id) throws SQLException {
        var user =
                db.one(
                        "SELECT u.user_id FROM os_reported_incident r JOIN os_user u ON"
                                + " u.user_id=r.reporter WHERE r.incident_id=? AND u.active=1 AND"
                                + " u.password_reset_required=0 AND u.role='requester' AND"
                                + " u.notifications=1",
                        id);
        if (user == null)
            throw new Failure(409, "An eligible reporter with inbox notifications is required");
        String previous = db.viewerId, role = db.viewerRole;
        boolean portal = db.employeePortal;
        try {
            db.viewerId = user.get("user_id").toString();
            db.viewerRole = "requester";
            db.employeePortal = true;
            EmployeeIncidents.detail(db, id);
            var def = Service.schema(db, "incident");
            FieldAccess.writing(db, def, map("state", "3", "comments", "Reply"));
            TypedFields.writing(def, map(), map("comments", "Reply"), db.viewerRole);
            return db.viewerId;
        } finally {
            db.viewerId = previous;
            db.viewerRole = role;
            db.employeePortal = portal;
        }
    }

    static void ask(Store.Db db, String id, String actor, Map<String, Object> input, long now)
            throws SQLException {
        TypedFields.require(
                input.keySet()
                        .equals(
                                Set.of(
                                        "operation",
                                        "revision",
                                        "question",
                                        "max_attempts",
                                        "wait_days")),
                "Supply a question, attempts, weekdays and current incident revision");
        String question = WorkJobs.text(input.get("question"), 4000);
        int attempts = Service.number(Objects.toString(input.get("max_attempts")), 1, 5);
        int days = Service.number(Objects.toString(input.get("wait_days")), 1, 30);
        var item = WorkTasks.record(db, "incident", id);
        checkStaff(db, id);
        if (!"2".equals(object(item.get("data")).get("state")))
            throw new Failure(409, "Start work on this incident before requesting information");
        String reporter = recipient(db, id);
        Service.update(
                db,
                "incident",
                item,
                map("state", "3"),
                actor,
                db.viewerRole,
                Objects.toString(input.get("revision")),
                "caller");
        IncidentFamilies.publicMessage(db, item, actor, question);
        db.update(
                "INSERT INTO"
                    + " os_caller_request(incident_id,owner_id,auth_revision,reporter,attempts,max_attempts,wait_days,next_at,answered,problem)"
                    + " SELECT ?,user_id,auth_revision,?,1,?,?,?,0,'' FROM os_user WHERE user_id=?",
                id,
                reporter,
                attempts,
                days,
                IncidentClosure.deadline(now, days, "weekdays"),
                db.viewerId);
        notice(
                db,
                id,
                reporter,
                "caller_report",
                "The service desk needs information. Open your report to reply.",
                now);
        Service.audit(
                db,
                item,
                actor,
                "incident.caller_requested",
                map("attempt", 1, "max_attempts", attempts, "wait_days", days));
    }

    private static void notice(
            Store.Db db, String incident, Object user, String kind, String message, long now)
            throws SQLException {
        String key = id();
        db.update(
                "INSERT INTO os_notice(notice_id,user_id,message,created_at) VALUES(?,?,?,?)",
                key,
                user,
                message,
                now);
        NoticeTargets.attach(db, key, kind, incident);
        if (kind.equals("caller_report")) IncidentMail.offer(db, incident, user, "question", now);
    }

    private static void notifyResponsibleDesk(Store.Db db, Map<String, Object> item, long now)
            throws SQLException {
        var schema = Service.schema(db, "incident");
        var assignment = object(schema.getOrDefault("assignment", map()));
        String field = Objects.toString(assignment.getOrDefault("user_field", "assigned_to"));
        var data = FieldAccess.visible(db, schema, object(item.get("data")));
        String value = Objects.toString(data.get(field), "");
        String lookup = "user_id";
        if (value.isBlank()) value = db.viewerId;
        else if (!assignment.containsKey("user_field")
                && !"account"
                        .equals(
                                object(TypedFields.rules(schema).getOrDefault(field, map()))
                                        .get("type"))) lookup = "name";
        var desk =
                db.one(
                        "SELECT user_id,role FROM os_user WHERE "
                                + lookup
                                + "=? AND role IN ('admin','agent') AND active=1 AND"
                                + " password_reset_required=0 AND notifications=1",
                        value);
        if (desk == null) return;
        String original = db.viewerId, role = db.viewerRole, id = item.get("sys_id").toString();
        try {
            db.viewerId = desk.get("user_id").toString();
            db.viewerRole = desk.get("role").toString();
            WorkTasks.record(db, "incident", id);
            FieldAccess.writing(db, schema, map("comments", "Read reply"));
            notice(
                    db,
                    id,
                    db.viewerId,
                    "caller_desk",
                    "A caller responded. Review the incident.",
                    now);
        } catch (Failure denied) {
            // A later ownership or access change can make a notification ineligible.
        } finally {
            db.viewerId = original;
            db.viewerRole = role;
        }
    }

    static void replied(Store.Db db, String id, long now) throws SQLException {
        // Claim only the first new reply from this report's named caller. The public reply and
        // this flag commit together, even if the staff account can no longer resume the record.
        if (db.update(
                        "UPDATE os_caller_request SET answered=1,next_at=?,problem='' WHERE"
                                + " incident_id=? AND reporter=? AND answered=0",
                        now,
                        id,
                        db.viewerId)
                == 1)
            process(db, db.one("SELECT * FROM os_caller_request WHERE incident_id=?", id), now);
    }

    static void tick(Store.Db db, long now) throws SQLException {
        EnterpriseData.lock(db);
        for (var row :
                db.all(
                        "SELECT * FROM os_caller_request WHERE next_at<=? ORDER BY"
                                + " next_at,incident_id LIMIT 25",
                        now)) process(db, row, now);
    }

    private static void process(Store.Db db, Map<String, Object> row, long now)
            throws SQLException {
        String id = row.get("incident_id").toString(), previous = db.viewerId, role = db.viewerRole;
        boolean portal = db.employeePortal;
        var checkpoint = db.connection.setSavepoint();
        try {
            var staff =
                    db.one(
                            "SELECT user_id,role,name FROM os_user WHERE user_id=?"
                                    + " AND role IN ('agent','admin') AND active=1 AND"
                                    + " password_reset_required=0 AND auth_revision=?",
                            row.get("owner_id"),
                            row.get("auth_revision"));
            if (staff == null) throw new Failure(403, "Staff authorization expired");
            db.viewerId = staff.get("user_id").toString();
            db.viewerRole = staff.get("role").toString();
            db.employeePortal = false;
            var item = WorkTasks.record(db, "incident", id);
            checkStaff(db, id);
            if (!"3".equals(object(item.get("data")).get("state"))
                    || db.count(
                                    "SELECT COUNT(*) FROM os_incident_hold WHERE incident_id=? AND"
                                            + " reason='caller'",
                                    id)
                            == 0) {
                db.update("DELETE FROM os_caller_request WHERE incident_id=?", id);
                return;
            }
            String actor = staff.get("name").toString(), revision = item.get("revision").toString();
            if (((Number) row.get("answered")).intValue() == 1) {
                Service.update(
                        db, "incident", item, map("state", "2"), actor, db.viewerRole, revision);
                Service.audit(
                        db,
                        item,
                        actor,
                        "incident.caller_answered",
                        map("reporter", row.get("reporter")));
                notifyResponsibleDesk(db, item, now);
                return;
            }
            String reporter = recipient(db, id);
            if (!reporter.equals(row.get("reporter"))) throw new Failure(409, "Reporter changed");
            int sent = ((Number) row.get("attempts")).intValue();
            if (sent < ((Number) row.get("max_attempts")).intValue()) {
                notice(
                        db,
                        id,
                        reporter,
                        "caller_report",
                        "The service desk is waiting for your reply.",
                        now);
                long due =
                        IncidentClosure.deadline(
                                now, ((Number) row.get("wait_days")).intValue(), "weekdays");
                db.update(
                        "UPDATE os_caller_request SET attempts=?,next_at=?,problem='' WHERE"
                                + " incident_id=?",
                        sent + 1,
                        due,
                        id);
                Service.audit(
                        db, item, actor, "incident.caller_reminded", map("attempt", sent + 1));
            } else {
                Service.update(
                        db,
                        "incident",
                        item,
                        map("state", "6"),
                        actor,
                        db.viewerRole,
                        revision,
                        "Resolved after the service desk received no caller response.");
                Service.audit(
                        db, item, actor, "incident.caller_no_response", map("attempts", sent));
            }
        } catch (Failure blocked) {
            db.connection.rollback(checkpoint);
            db.update(
                    "UPDATE os_caller_request SET next_at=?,problem=? WHERE incident_id=?",
                    now + 3_600_000L,
                    "Current access, notification settings or workflow rules require desk review",
                    id);
        } finally {
            db.viewerId = previous;
            db.viewerRole = role;
            db.employeePortal = portal;
            db.connection.releaseSavepoint(checkpoint);
        }
    }
}
