package ge.opensoft.openservice;

import static ge.opensoft.openservice.TypedFields.require;
import static ge.opensoft.openservice.Values.*;

import java.sql.SQLException;
import java.util.*;

/** Outages recorded from, or linked to, incidents, problems and changes, as the Brazil Task-Outage Relationship does. */
final class TaskOutages {
    private TaskOutages() {}

    private static Map<String, Object> entry(Store.Db db, Map<String, Object> row, long now) throws SQLException {
        long end = ((Number) row.get("end_ms")).longValue();
        Map<String, Object> ci;
        try {
            ci = Service.readRecord(db, "cmdb_ci", row.get("record_id").toString());
        } catch (Failure denied) {
            return null; // An outage on an item the viewer cannot read is never described to them.
        }
        return map("outage_id", row.get("outage_id"), "record_id", row.get("record_id"),
                "ci", FieldAccess.serialize(db, ci).get("short_description"), "kind", row.get("kind"), "summary", row.get("summary"),
                "status", ServiceOutages.status(row, now), "begin", ServiceOutages.stamp(((Number) row.get("begin_ms")).longValue()),
                "end", end == 0 ? "" : ServiceOutages.stamp(end), "origin", ((Number) row.get("origin")).intValue() == 1);
    }

    static Map<String, Object> page(Store.Db db, String table, String id, Map<String, String> args, long now) throws SQLException {
        ServiceOutages.staff(db);
        var item = Service.readRecord(db, table, id);
        require(Set.of("q").containsAll(args.keySet()), "Search configuration items with q only");
        var linked = new ArrayList<Map<String, Object>>();
        int hidden = 0;
        for (var row : db.all("SELECT o.*,t.origin FROM os_task_outage t JOIN os_ci_outage o ON o.outage_id=t.outage_id WHERE t.task_id=? ORDER BY o.begin_ms DESC,o.outage_id", id)) {
            var entry = entry(db, row, now);
            if (entry == null) hidden++;
            else linked.add(entry);
        }
        // Entries staff may still link: not cancelled, not yet ended, newest first.
        var open = new ArrayList<Map<String, Object>>();
        var parameters = new ArrayList<Object>(List.of(now, id));
        String readable = RecordAccess.filter(db, "o.record_id", parameters); // Unreadable items must not use up the 50 places.
        for (var row : db.all("SELECT o.*,0 AS origin FROM os_ci_outage o WHERE o.cancelled=0 AND (o.end_ms=0 OR o.end_ms>?) AND o.outage_id NOT IN (SELECT outage_id FROM os_task_outage WHERE task_id=?) AND " + readable + " ORDER BY o.begin_ms DESC,o.outage_id LIMIT 50", parameters.toArray())) {
            open.add(entry(db, row, now)); // The filter above leaves out unreadable items, so entry() is never null here.
        }
        String query = args.getOrDefault("q", "");
        Object items;
        try {
            items = ReferenceSearch.search(db, "cmdb_ci", map("q", query)).get("items");
        } catch (Failure denied) {
            if (denied.status != 403) throw denied;
            items = List.of();
        }
        boolean edit = RecordPolicy.allows(Service.schema(db, table), "update", db.viewerRole);
        return map("task", FieldAccess.serialize(db, item), "table", table, "outages", linked, "hidden_outages", hidden, "open", open, "query", query,
                "items", items, "can_edit", edit,
                "can_record", edit && RecordPolicy.allows(Service.schema(db, "cmdb_ci"), "update", db.viewerRole),
                "request_id", Values.id(), "now", ServiceOutages.stamp(now));
    }

    static Map<String, Object> save(Store.Db db, String table, String id, Object input, long now) throws Exception {
        ServiceOutages.staff(db);
        if (db.postgres) db.all("SELECT pg_advisory_xact_lock(18439,4)");
        var item = Service.record(db, table, id);
        RecordPolicy.require(Service.schema(db, table), "update", db.viewerRole);
        var body = object(input);
        String operation = WorkJobs.text(body.get("operation"), 20), outage, action;
        require(Set.of("create", "link", "unlink").contains(operation), "Choose create, link or unlink");
        if (operation.equals("create")) {
            require(body.keySet().equals(Set.of("operation", "ci", "request_id", "kind", "begin", "end", "summary", "evidence")),
                    "Provide the reviewed outage evidence only");
            String ci = WorkJobs.text(body.get("ci"), 32);
            var fields = new LinkedHashMap<>(body);
            fields.remove("ci");
            // The agent is recording impact from the task, not editing the item, so the item's current revision applies;
            // a replayed request reuses the revision it recorded, so an edit to the item since does not change its evidence.
            var prior = db.one("SELECT o.outage_id,h.detail FROM os_ci_outage o JOIN os_outage_history h ON h.outage_id=o.outage_id AND h.revision=1 WHERE o.record_id=? AND o.request_id=?",
                    ci, WorkJobs.text(body.get("request_id"), 32));
            // A request identity belongs to the record that recorded it, which may have unlinked the outage since.
            if (prior != null && db.all("SELECT detail FROM os_event WHERE record_id=? AND action='outage.recorded'", id).stream()
                    .noneMatch(event -> prior.get("outage_id").equals(object(event.get("detail")).get("outage_id"))))
                throw new Failure(409, "This request identity was used on the item page or by another record");
            fields.put("record_revision", prior == null ? ((Number) Service.record(db, "cmdb_ci", ci).get("revision")).intValue()
                    : object(prior.get("detail")).get("record_revision"));
            outage = ServiceOutages.save(db, ci, fields, now, false).get("outage_id").toString();
            action = "outage.recorded";
        } else {
            require(body.keySet().equals(Set.of("operation", "outage_id")), "Choose the outage entry only");
            outage = WorkJobs.text(body.get("outage_id"), 32);
            if (operation.equals("unlink")) {
                if (db.update("DELETE FROM os_task_outage WHERE outage_id=? AND task_id=?", outage, id) == 0)
                    throw new Failure(404, "This outage is not linked to the record");
                Service.audit(db, item, actor(db), "outage.unlinked", map("outage_id", outage));
                return page(db, table, id, Map.of(), now);
            }
            var row = db.one("SELECT record_id FROM os_ci_outage WHERE outage_id=?", outage);
            if (row == null) throw new Failure(404, "Outage not found");
            Service.readRecord(db, "cmdb_ci", row.get("record_id").toString());
            action = "outage.linked";
        }
        // A replayed create can resolve to an outage cancelled since, so both paths check.
        if (db.count("SELECT COUNT(*) FROM os_ci_outage WHERE outage_id=? AND cancelled<>0", outage) > 0)
            throw new Failure(409, "This outage entry is cancelled");
        if (db.one("SELECT outage_id FROM os_task_outage WHERE outage_id=? AND task_id=?", outage, id) == null) {
            require(db.count("SELECT COUNT(*) FROM os_task_outage WHERE task_id=?", id) < 50, "A record can link at most 50 outages");
            require(db.count("SELECT COUNT(*) FROM os_task_outage WHERE outage_id=?", outage) < 200, "An outage can link at most 200 records");
            db.update("INSERT INTO os_task_outage(outage_id,task_id,task_table,origin,created_at) VALUES(?,?,?,?,?)", outage, id, table,
                    operation.equals("create") ? 1 : 0, now);
            Service.audit(db, item, actor(db), action, map("outage_id", outage));
        }
        return page(db, table, id, Map.of(), now);
    }

    private static String actor(Store.Db db) throws SQLException {
        return Service.account(db, db.viewerId).get("name").toString();
    }

    /** The records linked to an outage that the viewer can read; hidden ones are counted, not named. */
    static Map<String, Object> tasks(Store.Db db, Object outage) throws SQLException {
        var visible = new ArrayList<Map<String, Object>>();
        int hidden = 0;
        for (var row : db.all("SELECT task_table,task_id,origin FROM os_task_outage WHERE outage_id=? ORDER BY created_at,task_id", outage)) {
            try {
                var task = Service.readRecord(db, row.get("task_table").toString(), row.get("task_id").toString());
                var data = FieldAccess.serialize(db, task);
                visible.add(map("table", row.get("task_table"), "sys_id", row.get("task_id"), "number", data.get("number"),
                        "short_description", data.get("short_description"), "origin", ((Number) row.get("origin")).intValue() == 1));
            } catch (Failure denied) {
                hidden++;
            }
        }
        return map("visible", visible, "hidden", hidden);
    }
}
