package ge.opensoft.openservice;

import static ge.opensoft.openservice.TypedFields.require;
import static ge.opensoft.openservice.Values.*;

import java.sql.SQLException;
import java.time.Instant;
import java.util.*;

/** Status for administrator-published services, visible to every signed-in account, derived from recorded outages (staff, monitor episode and circuit sources), with opt-in updates. */
final class ServiceStatus {
    private ServiceStatus() {}

    static final long DAY = ServiceOutages.DAY;
    /** Outages recorded on an item, plus those recorded on its parent service that list it as an affected offering; bind the id twice. */
    static final String AFFECTING = "(record_id=? OR outage_id IN (SELECT outage_id FROM os_outage_affected WHERE record_id=?))";
    /** Entries affecting an item, each with whether the service that recorded it shows summaries; bind the id twice. */
    private static final String ENTRIES = "SELECT *,COALESCE((SELECT details FROM os_status_service s WHERE s.record_id=os_ci_outage.record_id),0)"
            + " AS recorded_details FROM os_ci_outage WHERE " + AFFECTING;
    private static final Map<String, Integer> RANK = Map.of("no_issues", 0, "planned", 1, "degradation", 2, "outage", 3);
    static final Map<String, String> LABELS = Map.of("no_issues", "No issues", "planned", "Planned maintenance",
            "degradation", "Service degradation", "outage", "Outage");

    static Map<String, Object> published(Store.Db db, String id) throws SQLException {
        var service = db.one("SELECT record_id,label,details FROM os_status_service WHERE record_id=? AND published=1", id);
        if (service == null) throw new Failure(404, "Service status unavailable");
        return service;
    }

    private static long number(Map<String, Object> row, String key) {
        return ((Number) row.get(key)).longValue();
    }

    /** The most severe entry overlapping [from, to); an entry without an end is still in progress. */
    private static String worst(List<Map<String, Object>> rows, long from, long to) {
        String status = "no_issues";
        for (var row : rows) {
            long end = number(row, "end_ms");
            String kind = row.get("kind").toString();
            if (number(row, "begin_ms") < to && (end == 0 || end > from) && RANK.get(kind) > RANK.get(status)) status = kind;
        }
        return status;
    }

    private static Map<String, Object> entry(Map<String, Object> service, Map<String, Object> row, long now) {
        long end = number(row, "end_ms");
        return map("record_id", service.get("record_id"), "service", service.get("label"), "kind", row.get("kind"),
                "kind_label", LABELS.get(row.get("kind")), "status", ServiceOutages.status(row, now),
                "begin", ServiceOutages.stamp(number(row, "begin_ms")), "end", end == 0 ? "" : ServiceOutages.stamp(end),
                // The summary is staff-authored; it is shown only where an administrator chose to publish details, here and on the service that recorded it.
                "message", number(service, "details") == 1 && number(row, "recorded_details") == 1 ? row.get("summary") : "");
    }

    private static List<Map<String, Object>> open(Store.Db db, Object id, long now) throws SQLException {
        return db.all(ENTRIES + " AND cancelled=0 AND (end_ms=0 OR end_ms>?) ORDER BY begin_ms,outage_id", id, id, now);
    }

    static Map<String, Object> board(Store.Db db, long now) throws SQLException {
        var services = db.all("SELECT s.record_id,s.label,s.details,(SELECT COUNT(*) FROM os_status_subscription u WHERE u.record_id=s.record_id AND u.user_id=?) AS following FROM os_status_service s WHERE s.published=1 ORDER BY s.label,s.record_id LIMIT 250", db.viewerId);
        var current = new ArrayList<Map<String, Object>>();
        var planned = new ArrayList<Map<String, Object>>();
        for (var service : services) {
            var rows = open(db, service.get("record_id"), now);
            for (var row : rows) {
                long begin = number(row, "begin_ms");
                // Only planned maintenance can begin in the future; the planned list covers the next five days.
                if (begin <= now) current.add(entry(service, row, now));
                else if (begin <= now + 5 * DAY) planned.add(entry(service, row, now));
            }
            String status = worst(rows, now, now + 1);
            service.put("status", status);
            service.put("status_label", LABELS.get(status));
            service.put("following", number(service, "following") > 0);
            service.remove("details");
        }
        return map("services", services, "current", current, "planned", planned, "now", ServiceOutages.stamp(now));
    }

    static Map<String, Object> service(Store.Db db, String id, long now) throws SQLException {
        var service = published(db, id);
        long today = now - Math.floorMod(now, DAY), start = today - 89 * DAY;
        var rows = db.all("SELECT kind,begin_ms,end_ms FROM os_ci_outage WHERE " + AFFECTING + " AND cancelled=0 AND begin_ms<=? AND (end_ms=0 OR end_ms>?)", id, id, now, start);
        var days = new ArrayList<Map<String, Object>>();
        for (long day = start; day <= today; day += DAY) {
            String status = worst(rows, day, Math.min(day + DAY, now + 1));
            days.add(map("date", Instant.ofEpochMilli(day).toString().substring(0, 10), "status", status, "label", LABELS.get(status)));
        }
        var entries = new ArrayList<Map<String, Object>>();
        // Every ongoing entry (at most 1000 per item), then separate limits for ended and upcoming ones so neither pushes out the other.
        String visible = ENTRIES + " AND cancelled=0 AND begin_ms";
        for (var row : db.all("SELECT * FROM (" + visible + "<=? AND (end_ms=0 OR end_ms>?)) ongoing UNION ALL SELECT * FROM ("
                + visible + "<=? AND end_ms>? AND end_ms<=? ORDER BY begin_ms DESC,outage_id LIMIT 100) ended UNION ALL SELECT * FROM ("
                + visible + ">? AND (end_ms=0 OR end_ms>?) ORDER BY begin_ms,outage_id LIMIT 100) upcoming ORDER BY begin_ms DESC,outage_id",
                id, id, now, now, id, id, now, start, now, id, id, now, start))
            entries.add(entry(service, row, now));
        String status = worst(rows, now, now + 1);
        var parent = db.one("SELECT p.record_id,p.label FROM os_status_service s JOIN os_status_service p ON p.record_id=s.parent_id AND p.published=1 WHERE s.record_id=?", id);
        var offerings = db.all("SELECT record_id,label FROM os_status_service WHERE parent_id=? AND published=1 ORDER BY label,record_id", id);
        for (var offering : offerings) {
            String current = worst(open(db, offering.get("record_id"), now), now, now + 1);
            offering.put("status", current);
            offering.put("status_label", LABELS.get(current));
        }
        return map("record_id", id, "label", service.get("label"), "status", status, "status_label", LABELS.get(status),
                "offering_of", parent == null ? map() : parent, "offerings", offerings, "days", days, "entries", entries, "following",
                db.count("SELECT COUNT(*) FROM os_status_subscription WHERE record_id=? AND user_id=?", id, db.viewerId) > 0,
                "now", ServiceOutages.stamp(now));
    }

    static Map<String, Object> follow(Store.Db db, String id, Object input, long now) throws SQLException {
        published(db, id);
        var body = object(input);
        require(body.keySet().equals(Set.of("following")) && body.get("following") instanceof Boolean, "Choose whether to follow this service");
        if ((Boolean) body.get("following"))
            db.update("INSERT INTO os_status_subscription(record_id,user_id,created_at) VALUES(?,?,?) ON CONFLICT(record_id,user_id) DO NOTHING", id, db.viewerId, now);
        else db.update("DELETE FROM os_status_subscription WHERE record_id=? AND user_id=?", id, db.viewerId);
        return service(db, id, now);
    }

    static Map<String, Object> settings(Store.Db db, String id) throws SQLException {
        var row = db.one("SELECT label,details,published,revision,parent_id AS offering_of FROM os_status_service WHERE record_id=?", id);
        if (row == null) row = map("label", "", "details", 0, "published", 0, "revision", 0, "offering_of", "");
        row.put("followers", db.count("SELECT COUNT(*) FROM os_status_subscription WHERE record_id=?", id));
        row.put("offerings", db.all("SELECT record_id,label FROM os_status_service WHERE parent_id=? ORDER BY label,record_id", id));
        // A parent must be a published service that is not itself an offering: Brazil offerings sit one level under a service.
        // The current parent stays listed even when unpublished, so saving the form unchanged keeps the link: 250 published plus it.
        row.put("parents", db.all("SELECT record_id,label FROM os_status_service WHERE (published=1 AND parent_id='' OR record_id=?) AND record_id<>? ORDER BY label,record_id LIMIT 251",
                row.get("offering_of"), id));
        return row;
    }

    static Map<String, Object> publish(Store.Db db, String id, Object input) throws SQLException {
        Service.requireAccountAdministrator(db, db.viewerId);
        if (db.postgres) db.all("SELECT pg_advisory_xact_lock(18439,4)");
        var record = Service.record(db, "cmdb_ci", id);
        var body = object(input);
        var keys = new HashSet<>(body.keySet());
        keys.remove("offering_of");
        require(keys.equals(Set.of("revision", "label", "details", "published")), "Provide the reviewed status page fields only");
        var current = settings(db, id);
        ProblemInvestigations.revision(body.get("revision"), current.get("revision"));
        // Leaving out offering_of keeps the saved parent service.
        Object chosen = body.containsKey("offering_of") ? body.get("offering_of") : current.get("offering_of");
        require(chosen instanceof String text && (text.isEmpty() || text.matches("[0-9a-f]{32}")), "Choose the parent service by its record id, or none");
        String parent = (String) chosen;
        if (!parent.isEmpty() && !parent.equals(current.get("offering_of"))) {
            require(!parent.equals(id) && objects(current.get("parents")).stream().anyMatch(row -> row.get("record_id").equals(parent)),
                    "Choose a published service that is not itself an offering");
            require(objects(current.get("offerings")).isEmpty(), "A service with offerings cannot become an offering");
            require(db.count("SELECT COUNT(*) FROM os_status_service WHERE parent_id=?", parent) < 100, "A service can have at most 100 offerings");
        }
        require(body.get("details") instanceof Boolean && body.get("published") instanceof Boolean, "Choose whether to publish the service and its outage summaries");
        String label = WorkJobs.text(body.get("label"), 80);
        boolean published = (Boolean) body.get("published"), details = (Boolean) body.get("details");
        require(!published || db.count("SELECT COUNT(*) FROM os_status_service WHERE published=1 AND record_id<>?", id) < 250, "At most 250 services can be published");
        int revision = ((Number) body.get("revision")).intValue() + 1;
        db.update("INSERT INTO os_status_service(record_id,label,details,published,revision,parent_id) VALUES(?,?,?,?,?,?) ON CONFLICT(record_id) DO UPDATE SET label=excluded.label,details=excluded.details,published=excluded.published,revision=excluded.revision,parent_id=excluded.parent_id",
                id, label, details ? 1 : 0, published ? 1 : 0, revision, parent);
        Service.audit(db, record, Service.account(db, db.viewerId).get("name").toString(), "status_page.configured",
                map("label", label, "details", details, "published", published, "revision", revision, "offering_of", parent));
        return settings(db, id);
    }

    /** Tell followers of the recorded service and of each offering the outage affects, in the same transaction as the change. */
    static void announce(Store.Db db, String id, String outage, String operation, long now) throws SQLException {
        var targets = new ArrayList<Object>(List.of(id));
        for (var affected : db.all("SELECT record_id FROM os_outage_affected WHERE outage_id=? ORDER BY record_id", outage))
            targets.add(affected.get("record_id"));
        notify(db, targets, outage, operation, now);
    }

    /** Notifies followers of each published target once, the first target a person follows naming the service. */
    static void notify(Store.Db db, List<Object> targets, String outage, String operation, long now) throws SQLException {
        var row = db.one("SELECT kind,begin_ms,end_ms FROM os_ci_outage WHERE outage_id=?", outage);
        long begin = number(row, "begin_ms"), end = number(row, "end_ms");
        // An entry recorded or withdrawn after it already ended changes history, not anyone's current work.
        if (!operation.equals("close") && end != 0 && end <= now) return;
        var told = new HashSet<Object>();
        for (Object target : targets) {
            var service = db.one("SELECT label FROM os_status_service WHERE record_id=? AND published=1", target);
            if (service == null) continue;
            String prefix = service.get("label") + ": " + LABELS.get(row.get("kind")), message = switch (operation) {
                case "create" -> prefix + (begin > now ? " scheduled from " : " since ") + ServiceOutages.stamp(begin)
                        + (end == 0 ? "" : " until " + ServiceOutages.stamp(end)) + ".";
                case "close" -> prefix + " ended at " + ServiceOutages.stamp(end) + ".";
                default -> prefix + " entry withdrawn.";
            };
            for (var user : db.all("SELECT u.user_id FROM os_status_subscription s JOIN os_user u ON u.user_id=s.user_id WHERE s.record_id=? AND u.active=1 AND u.notifications=1 AND u.password_reset_required=0 ORDER BY u.user_id", target)) {
                if (!told.add(user.get("user_id"))) continue;
                String notice = Values.id();
                db.update("INSERT INTO os_notice(notice_id,user_id,message,created_at) VALUES(?,?,?,?)", notice, user.get("user_id"), message, now);
                NoticeTargets.attach(db, notice, "service_status", target.toString());
            }
        }
    }
}
