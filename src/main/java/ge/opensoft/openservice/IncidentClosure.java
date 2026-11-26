package ge.opensoft.openservice;

import static ge.opensoft.openservice.Values.*;

import java.sql.SQLException;
import java.time.*;
import java.util.*;

/**
 * Resolution timers are prospective and retain the settings in force when the incident was
 * resolved.
 */
final class IncidentClosure {
    private IncidentClosure() {}

    private static Map<String, Object> policy(Store.Db db) throws SQLException {
        return db.one("SELECT * FROM os_incident_close_policy WHERE id=1");
    }

    static void configure(Store.Db db, Map<String, Object> input) throws SQLException {
        EnterpriseData.lock(db);
        TypedFields.require(
                input.keySet().equals(Set.of("revision", "days", "basis", "calendar")),
                "Supply the current revision, days, clock basis and calendar");
        int revision =
                Service.number(Objects.toString(input.get("revision")), 0, Integer.MAX_VALUE);
        int days = Service.number(Objects.toString(input.get("days")), 0, 90);
        String basis = Objects.toString(input.get("basis")),
                calendar = Objects.toString(input.get("calendar"));
        TypedFields.require(
                Set.of("resolution", "activity").contains(basis),
                "Choose resolution time or latest activity");
        TypedFields.require(
                Set.of("calendar", "weekdays").contains(calendar),
                "Choose calendar days or weekdays");
        if (db.update(
                        "UPDATE os_incident_close_policy SET revision=revision+1,"
                                + " days=?,basis=?,calendar=?,owner_id=?,auth_revision=(SELECT"
                                + " auth_revision FROM os_user WHERE user_id=?) WHERE id=1 AND"
                                + " revision=?",
                        days,
                        basis,
                        calendar,
                        db.viewerId,
                        db.viewerId,
                        revision)
                != 1) throw new Failure(409, "The closure policy changed. Reload before saving.");
        if (days == 0) db.update("DELETE FROM os_incident_timer");
        SecurityEvents.record(
                db,
                db.viewerId,
                db.viewerId,
                "incident.closure_policy",
                map("revision", revision + 1, "days", days, "basis", basis, "calendar", calendar));
    }

    private static Map<String, Object> owner(Store.Db db, Map<String, Object> policy)
            throws SQLException {
        return db.one(
                "SELECT user_id,name FROM os_user WHERE user_id=? AND role='admin' AND active=1 AND"
                        + " password_reset_required=0 AND auth_revision=?",
                policy.get("owner_id"),
                policy.get("auth_revision"));
    }

    static Map<String, Object> dashboard(Store.Db db) throws SQLException {
        var config = policy(db);
        config.put("authorized", owner(db, config) != null);
        var params = new ArrayList<Object>();
        String visible = RecordAccess.filter(db, "t.incident_id", params, true);
        RecordPolicy.read(db, Service.schema(db, "incident"));
        var pending =
                db.all(
                        "SELECT t.incident_id,t.due_at,t.problem,r.data FROM os_incident_timer t"
                            + " JOIN os_record r ON r.sys_id=t.incident_id WHERE "
                                + visible
                                + " ORDER BY t.next_at,t.incident_id LIMIT 100",
                        params.toArray());
        for (var timer : pending) {
            timer.put("number", object(timer.remove("data")).get("number"));
            timer.put("deadline", display(timer.get("due_at")));
        }
        config.put("pending", pending);
        return config;
    }

    static long deadline(long start, int days, String calendar) {
        var time = Instant.ofEpochMilli(start).atZone(ZoneOffset.UTC);
        if ("calendar".equals(calendar)) return time.plusDays(days).toInstant().toEpochMilli();
        while (days > 0) {
            time = time.plusDays(1);
            if (time.getDayOfWeek().getValue() <= 5) days--;
        }
        return time.toInstant().toEpochMilli();
    }

    private static String display(Object millis) {
        return Instant.ofEpochMilli(((Number) millis).longValue()).toString();
    }

    static void changed(
            Store.Db db, Map<String, Object> record, Map<String, Object> before, long now)
            throws SQLException {
        if (!"incident".equals(record.get("table"))) return;
        Object id = record.get("sys_id");
        if (!"6".equals(object(record.get("data")).get("state"))) {
            if ("6".equals(before.get("state")))
                db.update("DELETE FROM os_incident_timer WHERE incident_id=?", id);
        } else if ("6".equals(before.get("state"))) {
            activity(db, id, now);
        } else {
            IncidentMail.resolved(db, id, now);
            var config = policy(db);
            int days = ((Number) config.get("days")).intValue();
            if (days == 0 || IncidentFamilies.major(db, id.toString())) return;
            long due = deadline(now, days, config.get("calendar").toString());
            db.update(
                    "INSERT INTO"
                        + " os_incident_timer(incident_id,days,basis,calendar,policy_revision,resolved_at,due_at,next_at,problem)"
                        + " VALUES(?,?,?,?,?,?,?,?,'')",
                    id,
                    days,
                    config.get("basis"),
                    config.get("calendar"),
                    config.get("revision"),
                    now,
                    due,
                    due);
        }
    }

    static void activity(Store.Db db, Object id, long now) throws SQLException {
        var timer =
                db.one(
                        "SELECT days,calendar FROM os_incident_timer WHERE incident_id=? AND"
                                + " basis='activity'",
                        id);
        if (timer != null) {
            long due =
                    deadline(
                            now,
                            ((Number) timer.get("days")).intValue(),
                            timer.get("calendar").toString());
            db.update(
                    "UPDATE os_incident_timer SET due_at=?,next_at=?,problem='' WHERE incident_id=?"
                            + " AND due_at<=?",
                    due,
                    due,
                    id,
                    due);
        }
    }

    static void tick(Store.Db db, long now) throws SQLException {
        EnterpriseData.lock(db);
        var due =
                db.all(
                        "SELECT incident_id,policy_revision,due_at FROM os_incident_timer WHERE"
                                + " next_at<=? ORDER BY next_at,incident_id LIMIT 25",
                        now);
        if (due.isEmpty()) return;
        var actor = owner(db, policy(db));
        if (actor == null) return;
        String previous = db.viewerId, role = db.viewerRole;
        try {
            db.viewerId = actor.get("user_id").toString();
            db.viewerRole = "admin";
            for (var timer : due) close(db, timer, actor.get("name").toString(), now);
        } finally {
            db.viewerId = previous;
            db.viewerRole = role;
        }
    }

    private static void close(Store.Db db, Map<String, Object> timer, String actor, long now)
            throws SQLException {
        String id = timer.get("incident_id").toString();
        var checkpoint = db.connection.setSavepoint();
        try {
            var item = Service.record(db, "incident", id);
            if ("6".equals(object(item.get("data")).get("state"))
                    && !IncidentFamilies.major(db, id)) {
                Service.update(
                        db,
                        "incident",
                        item,
                        map("state", "7"),
                        actor,
                        db.viewerRole,
                        item.get("revision").toString());
                Service.audit(
                        db,
                        item,
                        actor,
                        "incident.auto_closed",
                        map(
                                "policy_revision",
                                timer.get("policy_revision"),
                                "deadline",
                                display(timer.get("due_at"))));
            } else db.update("DELETE FROM os_incident_timer WHERE incident_id=?", id);
        } catch (Failure blocked) {
            db.connection.rollback(checkpoint);
            db.update(
                    "UPDATE os_incident_timer SET next_at=?,problem=? WHERE incident_id=?",
                    now + 3_600_000L,
                    "Current record access or workflow rules prevent closure",
                    id);
        } finally {
            db.connection.releaseSavepoint(checkpoint);
        }
    }

    static Map<String, Object> receipt(Store.Db db, String id) throws SQLException {
        var receipt = EmployeeIncidents.detail(db, id);
        receipt.putAll(
                map(
                        "caller_response", null,
                        "closure_due",
                        null,
                        "previous_report",
                        null,
                        "next_report",
                        null,
                        "can_followup",
                        false));
        if (!FieldAccess.allowed(db, Service.schema(db, "incident"), "state")) return receipt;
        if (Boolean.TRUE.equals(receipt.get("comments_allowed"))) {
            var waiting = db.one("SELECT attempts,max_attempts,next_at FROM os_caller_request WHERE incident_id=? AND answered=0 AND problem=''",id);
            if (waiting != null) {
                waiting.put("next_check",display(waiting.remove("next_at")));
                receipt.put("caller_response",waiting);
            }
        }
        var timer = db.one("SELECT due_at FROM os_incident_timer WHERE incident_id=?", id);
        if (timer != null) receipt.put("closure_due", display(timer.get("due_at")));
        var next = db.one("SELECT followup_id FROM os_incident_followup WHERE original_id=?", id);
        var prior = db.one("SELECT original_id FROM os_incident_followup WHERE followup_id=?", id);
        receipt.put("next_report", visibleLink(db, next, "followup_id"));
        receipt.put("previous_report", visibleLink(db, prior, "original_id"));
        receipt.put("can_followup", next == null && eligible(db, id));
        return receipt;
    }

    private static String visibleLink(Store.Db db, Map<String, Object> link, String field)
            throws SQLException {
        if (link == null) return null;
        String target = link.get(field).toString();
        try {
            EmployeeIncidents.detail(db, target);
            return target;
        } catch (Failure denied) {
            return null;
        }
    }

    private static boolean eligible(Store.Db db, String id) throws SQLException {
        if (!"requester".equals(db.viewerRole)) return false;
        // EmployeeIncidents.detail has already checked report ownership, inherited access and
        // visibility.
        var original = db.one("SELECT data FROM os_record WHERE sys_id=?", id);
        return "7".equals(object(original.get("data")).get("state"))
                && !IncidentFamilies.major(db, id);
    }

    static Map<String, Object> followup(
            Store.Db db, String id, String actor, Map<String, Object> input) throws SQLException {
        EnterpriseData.lock(db);
        var original = EmployeeIncidents.detail(db, id);
        var definition = Service.schema(db, "incident");
        if (!FieldAccess.allowed(db, definition, "state") || !eligible(db, id))
            throw new Failure(409, "An eligible closed report is required");
        RecordPolicy.require(definition, "create", db.viewerRole);
        TypedFields.require(
                input.keySet()
                        .equals(
                                Set.of(
                                        "operation",
                                        "revision",
                                        "short_description",
                                        "description")),
                "Supply a summary, details and original report revision");
        var fields =
                map(
                        "short_description",
                        input.get("short_description"),
                        "description",
                        input.get("description"));
        FieldAccess.writing(db, definition, fields);
        String key;
        var existing =
                db.one(
                        "SELECT r.incident_id,r.submission_key FROM os_incident_followup f JOIN"
                                + " os_reported_incident r ON r.incident_id=f.followup_id WHERE"
                                + " f.original_id=?",
                        id);
        if (existing == null) {
            if (!original.get("revision")
                    .toString()
                    .equals(Objects.toString(input.get("revision"))))
                throw new Failure(409, "The report changed. Reload before creating a follow-up.");
            key = id();
        } else {
            EmployeeIncidents.detail(db, existing.get("incident_id").toString());
            key = existing.get("submission_key").toString();
        }
        fields.put("key", key);
        var report = EmployeeIncidents.create(db, actor, fields);
        if (existing == null) {
            db.update(
                    "INSERT INTO os_incident_followup(original_id,followup_id) VALUES(?,?)",
                    id,
                    report.get("incident_id"));
            Service.audit(
                    db,
                    map("sys_id", id, "table", "incident"),
                    actor,
                    "incident.followup_created",
                    map());
        }
        return receipt(db, report.get("incident_id").toString());
    }
}
