package ge.opensoft.openservice;

import static ge.opensoft.openservice.TypedFields.require;
import static ge.opensoft.openservice.Values.*;

import java.sql.SQLException;
import java.util.*;

/**
 * Controlled publication of repeatable low-risk changes. Each launch uses one immutable edition.
 */
final class StandardChanges {
    private StandardChanges() {}

    private static final String TABLE = "change_request";
    private static final Set<String> PLAN =
            Set.of(
                    "title",
                    "implementation",
                    "impact",
                    "backout",
                    "test",
                    "impact_score",
                    "likelihood",
                    "tasks");

    private static void desk(Store.Db db) throws SQLException {
        if (!Set.of("admin", "agent").contains(db.viewerRole))
            throw new Failure(403, "Change desk access required");
        var schema = Service.schema(db, TABLE);
        RecordPolicy.read(db, schema);
        for (String field :
                List.of("short_description", "description", "implementation_plan", "risk", "state"))
            if (!FieldAccess.allowed(db, schema, field))
                throw new Failure(403, "Change plan fields are restricted");
    }

    static Map<String, Object> catalog(Store.Db db, String after) throws SQLException {
        desk(db);
        var args = new ArrayList<Object>(List.of(after));
        String scope = RecordAccess.filter(db, "t.group_id", args);
        var rows =
                db.all(
                        "SELECT"
                            + " t.id,t.latest,t.active_version,t.retired,COALESCE(published.title,v.title)"
                            + " AS title,v.status FROM os_standard_template t JOIN"
                            + " os_standard_version v ON v.template_id=t.id AND v.version=t.latest"
                            + " LEFT JOIN os_standard_version published ON"
                            + " published.template_id=t.id AND published.version=t.active_version"
                            + " JOIN os_record g ON g.sys_id=t.group_id WHERE t.id>? AND "
                                + scope
                                + " ORDER BY t.id LIMIT 51",
                        args.toArray());
        String next = "";
        if (rows.size() > 50) {
            rows.removeLast();
            next = rows.getLast().get("id").toString();
        }
        var groups = Service.page(db, "sys_user_group", Map.of("sysparm_limit", "100"), "").rows();
        return map(
                "templates",
                rows,
                "groups",
                groups,
                "next",
                next,
                "can_edit",
                RecordPolicy.allows(Service.schema(db, TABLE), "update", db.viewerRole));
    }

    private static Map<String, Object> template(Store.Db db, String id) throws SQLException {
        var row = db.one("SELECT * FROM os_standard_template WHERE id=?", id);
        if (row == null) throw new Failure(404, "Template unavailable");
        var group = Service.readRecord(db, "sys_user_group", row.get("group_id").toString());
        row.put(
                "group_name",
                FieldAccess.serialize(db, group).getOrDefault("short_description", "Team"));
        return row;
    }

    private static Map<String, Object> edition(Store.Db db, String id, Object version)
            throws SQLException {
        return db.one(
                "SELECT * FROM os_standard_version WHERE template_id=? AND version=?", id, version);
    }

    static Map<String, Object> detail(Store.Db db, String id) throws SQLException {
        desk(db);
        var row = template(db, id);
        var latest = edition(db, id, row.get("latest"));
        return map(
                "template",
                row,
                "latest",
                latest,
                "active",
                edition(db, id, row.get("active_version")),
                "reviewable",
                "admin".equals(db.viewerRole)
                        && !db.viewerId.equals(latest.get("author_id"))
                        && "pending".equals(latest.get("status")),
                "history",
                db.all(
                        "SELECT"
                            + " version,kind,title,status,author,created,reviewer,reviewed,reason,decision,definition"
                            + " FROM os_standard_version WHERE template_id=? ORDER BY version DESC"
                            + " LIMIT 50",
                        id),
                "can_edit",
                RecordPolicy.allows(Service.schema(db, TABLE), "update", db.viewerRole),
                "request_key",
                id());
    }

    private static void fields(Map<String, Object> body, Set<String> expected) {
        require(body.keySet().equals(expected), "Supply only fields for the selected operation");
    }

    private static int integer(Map<String, Object> body, String key, int min, int max) {
        return Service.number(Objects.toString(body.get(key), ""), min, max);
    }

    private static Map<String, Object> definition(Map<String, Object> body) {
        var result = map("title", WorkJobs.text(body.get("title"), 160));
        for (String key : List.of("implementation", "impact", "backout", "test"))
            result.put(key, WorkJobs.text(body.get(key), 4000));
        int impact = integer(body, "impact_score", 1, 5),
                likelihood = integer(body, "likelihood", 1, 5);
        require(
                impact * likelihood < 6,
                "Only low-risk procedures qualify for the standard catalog");
        result.put("impact_score", impact);
        result.put("likelihood", likelihood);
        var tasks = new ArrayList<String>();
        for (String line : WorkJobs.text(body.get("tasks"), 2000).lines().toList())
            tasks.add(WorkJobs.text(line, 160));
        require(tasks.size() <= 8, "Choose up to eight ordered tasks");
        result.put("tasks", tasks);
        return result;
    }

    static Map<String, Object> change(
            Store.Db db, String id, Map<String, Object> actor, Object input) throws SQLException {
        EnterpriseData.lock(db);
        Authentication.requireCurrent(db, actor);
        desk(db);
        RecordPolicy.require(Service.schema(db, TABLE), "update", db.viewerRole);
        var body = object(input);
        String op = WorkJobs.text(body.get("operation"), 12);
        if (id.isEmpty()) {
            require(op.equals("propose"), "Choose a template to manage");
            var keys = new HashSet<>(PLAN);
            keys.addAll(Set.of("operation", "group_id", "reason"));
            fields(body, keys);
            String group = WorkJobs.text(body.get("group_id"), 32);
            Service.readRecord(db, "sys_user_group", group);
            String created = id();
            db.update(
                    "INSERT INTO os_standard_template(id,group_id,latest,active_version,retired)"
                        + " VALUES(?,?,0,0,0)",
                    created,
                    group);
            propose(db, created, 1, "publish", definition(body), actor, body);
            return map("id", created);
        }
        var row = template(db, id);
        if (op.equals("order")) return order(db, id, row, actor, body);
        int latest = ((Number) row.get("latest")).intValue();
        ProblemInvestigations.revision(integer(body, "version", 1, Integer.MAX_VALUE), latest);
        var previous = edition(db, id, latest);
        if (Set.of("approve", "reject").contains(op)) {
            fields(body, Set.of("operation", "version", "decision"));
            Service.requireAccountAdministrator(db, db.viewerId);
            if (db.viewerId.equals(previous.get("author_id")))
                throw new Failure(403, "An independent change manager must review");
            if (!"pending".equals(previous.get("status")))
                throw new Failure(409, "This proposal already has a decision");
            boolean approve = op.equals("approve");
            db.update(
                    "UPDATE os_standard_version SET"
                        + " status=?,reviewer_id=?,reviewer_revision=?,reviewer=?,decision=?,reviewed=?"
                        + " WHERE template_id=? AND version=?",
                    approve ? "approved" : "rejected",
                    db.viewerId,
                    actor.get("auth_revision"),
                    actor.get("name"),
                    WorkJobs.text(body.get("decision"), 2000),
                    now(),
                    id,
                    latest);
            if (approve) {
                boolean retire = "retire".equals(previous.get("kind"));
                db.update(
                        "UPDATE os_standard_template SET active_version=?,retired=? WHERE id=?",
                        retire ? 0 : latest,
                        retire ? 1 : 0,
                        id);
            }
        } else {
            require(
                    Set.of("revise", "retire").contains(op),
                    "Choose a supported catalog operation");
            if ("pending".equals(previous.get("status"))
                    || ((Number) row.get("retired")).intValue() != 0)
                throw new Failure(
                        409, "Decide the outstanding proposal or choose a current template");
            var keys = new HashSet<>(Set.of("operation", "version", "reason"));
            Map<String, Object> candidate;
            if (op.equals("revise")) {
                keys.addAll(PLAN);
                fields(body, keys);
                candidate = definition(body);
            } else {
                fields(body, keys);
                var active = edition(db, id, row.get("active_version"));
                if (active == null)
                    throw new Failure(409, "Only a published template can be retired");
                candidate = object(active.get("definition"));
            }
            propose(db, id, latest + 1, op, candidate, actor, body);
        }
        return map("id", id);
    }

    private static void propose(
            Store.Db db,
            String id,
            int number,
            String kind,
            Map<String, Object> spec,
            Map<String, Object> actor,
            Map<String, Object> body)
            throws SQLException {
        db.update(
                "INSERT INTO"
                    + " os_standard_version(template_id,version,kind,status,title,definition,author_id,author,reason,created)"
                    + " VALUES(?,?,?,'pending',?,?,?,?,?,?)",
                id,
                number,
                kind,
                spec.get("title"),
                JSON.writeValueAsString(spec),
                db.viewerId,
                actor.get("name"),
                WorkJobs.text(body.get("reason"), 2000),
                now());
        db.update("UPDATE os_standard_template SET latest=? WHERE id=?", number, id);
    }

    private static Map<String, Object> order(
            Store.Db db,
            String id,
            Map<String, Object> template,
            Map<String, Object> actor,
            Map<String, Object> body)
            throws SQLException {
        fields(body, Set.of("operation", "version", "key"));
        String key = JourneyForms.id(body, "key");
        int version = integer(body, "version", 1, Integer.MAX_VALUE);
        var receipt =
                db.one(
                        "SELECT template_id,version,change_id FROM os_standard_order WHERE"
                            + " operator_id=? AND request_key=?",
                        db.viewerId,
                        key);
        if (receipt != null) {
            if (!id.equals(receipt.get("template_id"))
                    || version != ((Number) receipt.get("version")).intValue())
                throw new Failure(
                        409, "Submission key already used for another template or edition");
            Service.readRecord(db, TABLE, receipt.get("change_id").toString());
            return receipt;
        }
        if (version != ((Number) template.get("active_version")).intValue())
            throw new Failure(409, "Reload the current published edition");
        var published = edition(db, id, version);
        if (db.count(
                        "SELECT COUNT(*) FROM os_user WHERE user_id=? AND role='admin' AND active=1"
                            + " AND password_reset_required=0 AND auth_revision=?",
                        published.get("reviewer_id"),
                        published.get("reviewer_revision"))
                != 1) throw new Failure(409, "Renew the template approval before raising a change");
        var spec = object(published.get("definition"));
        String name = actor.get("name").toString();
        var item =
                Service.create(
                        db,
                        TABLE,
                        map(
                                "short_description",
                                spec.get("title"),
                                "description",
                                spec.get("impact"),
                                "assignment_group",
                                template.get("group_id")),
                        name);
        String change = item.get("sys_id").toString();
        var taskPage =
                WorkTasks.command(
                        db,
                        TABLE,
                        change,
                        map(
                                "operation",
                                "configure",
                                "revision",
                                0,
                                "record_revision",
                                0,
                                "close_at",
                                "closed"));
        var predecessors = new ArrayList<String>();
        for (Object title : (List<?>) spec.get("tasks")) {
            taskPage =
                    WorkTasks.command(
                            db,
                            TABLE,
                            change,
                            map(
                                    "operation",
                                    "create",
                                    "revision",
                                    object(taskPage.get("plan")).get("revision"),
                                    "record_revision",
                                    Integer.parseInt(
                                            object(taskPage.get("parent"))
                                                    .get("sys_mod_count")
                                                    .toString()),
                                    "summary",
                                    title,
                                    "details",
                                    spec.get("implementation"),
                                    "required",
                                    true,
                                    "group_id",
                                    template.get("group_id"),
                                    "predecessors",
                                    predecessors));
            predecessors.clear();
            predecessors.add(objects(taskPage.get("tasks")).getLast().get("task_id").toString());
        }
        var plan = new LinkedHashMap<>(spec);
        plan.remove("title");
        plan.remove("tasks");
        plan.put("revision", 0);
        plan.put(
                "record_revision",
                Integer.parseInt(object(taskPage.get("parent")).get("sys_mod_count").toString()));
        plan.put("ready", true);
        ChangePlanning.save(db, change, plan);
        item = ChangePlanning.record(db, change);
        Service.update(db, TABLE, item, map("state", "review"), name, db.viewerRole, null);
        var schema = Service.schema(db, TABLE);
        boolean preapproved = mayApplyApproval(schema, db.viewerRole);
        db.update(
                "INSERT INTO"
                    + " os_standard_order(operator_id,request_key,template_id,version,change_id,approval_revision)"
                    + " VALUES(?,?,?,?,?,?)",
                db.viewerId,
                key,
                id,
                version,
                change,
                preapproved ? item.get("revision") : -1);
        if (preapproved)
            Service.update(db, TABLE, item, map("state", "approved"), name, db.viewerRole, null);
        Service.audit(
                db,
                item,
                name,
                "change.standard_ordered",
                map(
                        "template_id",
                        id,
                        "version",
                        version,
                        "approved_by",
                        published.get("reviewer"),
                        "preapproved",
                        preapproved));
        return map("change_id", change, "template_id", id, "version", version);
    }

    private static boolean mayApplyApproval(Map<String, Object> schema, String role) {
        try {
            TypedFields.transition(schema, "approved", role);
        } catch (Failure restricted) {
            return false;
        }
        return ApprovalGate.required(schema, "approved") == 0
                && ((List<?>) object(schema.get("flow")).getOrDefault("review", List.of()))
                        .contains("approved");
    }

    static boolean executionReady(Store.Db db, Map<String, Object> item) throws SQLException {
        return !TABLE.equals(item.get("table"))
                || "implement".equals(object(item.get("data")).get("state"))
                || db.count(
                                "SELECT COUNT(*) FROM os_standard_order WHERE change_id=?",
                                item.get("sys_id"))
                        == 0;
    }

    /** A grant exists only inside the order transaction at the exact freshly prepared revision. */
    static boolean consumeApproval(Store.Db db, Map<String, Object> item, Object target)
            throws SQLException {
        return "approved".equals(target)
                && db.update(
                                "UPDATE os_standard_order SET approval_revision=-1 WHERE"
                                    + " change_id=? AND operator_id=? AND approval_revision=?",
                                item.get("sys_id"),
                                db.viewerId,
                                item.get("revision"))
                        == 1;
    }
}
