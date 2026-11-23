package ge.opensoft.openservice;

import static ge.opensoft.openservice.TypedFields.require;
import static ge.opensoft.openservice.Values.*;

import java.sql.SQLException;
import java.util.*;

/** Group-scoped catalog editing. The employee-facing projection contains only offering copy. */
final class CatalogueAuthors {
    private CatalogueAuthors() {}

    private static final String MEMBERS =
            """
            FROM os_catalog_authority a JOIN os_offering o ON o.offering_id=a.offering_id
            JOIN os_group_member m ON a.group_id=m.group_id
            JOIN os_record g ON g.sys_id=m.group_id AND g."table"='sys_user_group'
            JOIN os_user u ON u.user_id=m.user_id
            WHERE o.active=1 AND u.active=1 AND u.role IN ('requester','agent') AND u.user_id=?
            """;

    static List<Map<String, Object>> offerings(Store.Db db) throws SQLException {
        return db.all(
                "SELECT o.offering_id,o.name " + MEMBERS + " ORDER BY o.name,o.offering_id",
                db.viewerId);
    }

    static Map<String, Object> policy(Store.Db db, String id) throws SQLException {
        Service.requireAccountAdministrator(db, db.viewerId);
        var live =
                db.one(
                        "SELECT offering_id,name FROM os_offering WHERE offering_id=? AND"
                            + " offering_id NOT IN (SELECT draft_id FROM os_catalog_draft)",
                        id);
        if (live == null) throw new Failure(404, "Original offering not found");
        var grant =
                db.one(
                        "SELECT group_id,scope,revision FROM os_catalog_authority WHERE"
                            + " offering_id=?",
                        id);
        return map(
                "live",
                live,
                "grant",
                grant == null ? map("group_id", "", "scope", "description", "revision", 0) : grant);
    }

    static Map<String, Object> configure(Store.Db db, String id, Object input) throws SQLException {
        EnterpriseData.lock(db);
        var before = object(policy(db, id).get("grant"));
        var body = object(input);
        require(
                body.keySet().equals(Set.of("revision", "group_id", "scope")),
                "Provide group, editing scope and current revision");
        ProblemInvestigations.revision(body.get("revision"), before.get("revision"));
        require(body.get("group_id") instanceof String, "Select a group or clear the assignment");
        String group = body.get("group_id").toString(),
                scope = WorkJobs.text(body.get("scope"), 24);
        require(
                Set.of("description", "name_description").contains(scope),
                "Choose which fields the group may edit");
        if (!group.isEmpty()) Service.readRecord(db, "sys_user_group", group);
        if (!group.equals(before.get("group_id")) || !scope.equals(before.get("scope"))) {
            db.update(
                    "INSERT INTO os_catalog_authority(offering_id,group_id,scope,revision)"
                        + " VALUES(?,?,?,1) ON CONFLICT(offering_id) DO UPDATE SET"
                        + " group_id=excluded.group_id,scope=excluded.scope,revision=os_catalog_authority.revision+1",
                    id,
                    group,
                    scope);
            SecurityEvents.record(
                    db,
                    db.viewerId,
                    db.viewerId,
                    "catalogue.authority_changed",
                    map("offering_id", id, "group_id", group, "scope", scope));
        }
        return policy(db, id);
    }

    static boolean authorized(Store.Db db, String live, Map<String, Object> draft)
            throws SQLException {
        int rev = ((Number) draft.get("delegated_revision")).intValue();
        return rev == 0
                || db.count(
                                "SELECT COUNT(*) "
                                        + MEMBERS
                                        + " AND o.offering_id=? AND a.revision=?",
                                draft.get("owner_id"),
                                live,
                                rev)
                        > 0;
    }

    static Map<String, Object> page(Store.Db db, String id) throws SQLException {
        var live =
                db.one(
                        "SELECT o.offering_id,o.name,o.description,o.revision,a.revision AS"
                            + " authority_revision,a.scope "
                                + MEMBERS
                                + " AND o.offering_id=?",
                        db.viewerId,
                        id);
        if (live == null) throw new Failure(404, "Assigned offering not found");
        var checkout = CatalogueDrafts.checkout(db, id);
        Map<String, Object> working = null;
        if (checkout != null
                && Boolean.TRUE.equals(checkout.get("owned"))
                && live.get("authority_revision").equals(checkout.get("delegated_revision"))) {
            working =
                    db.one(
                            "SELECT offering_id,name,description,revision FROM os_offering WHERE"
                                + " offering_id=?",
                            checkout.get("draft_id"));
            working.put("state", checkout.get("state"));
        }
        var decision =
                db.one(
                        """
SELECT operation,reason,occurred FROM os_catalog_release_event WHERE live_id=? AND operation IN ('return','publish','discard')
AND draft_id=(SELECT draft_id FROM os_catalog_release_event WHERE live_id=? AND operation='author_checkout' AND actor_id=? ORDER BY seq DESC LIMIT 1)
ORDER BY seq DESC LIMIT 1
""",
                        id,
                        id,
                        db.viewerId);
        return map(
                "live", live, "busy", checkout != null, "working", working, "decision", decision);
    }

    static Map<String, Object> change(
            Store.Db db, String id, Map<String, Object> actor, Object input) throws SQLException {
        EnterpriseData.lock(db);
        Authentication.requireCurrent(db, actor);
        var view = page(db, id);
        var live = object(view.get("live"));
        var body = object(input);
        String op = WorkJobs.text(body.get("operation"), 12);
        ProblemInvestigations.revision(
                body.get("authority_revision"), live.get("authority_revision"));
        int liveRevision = ((Number) live.get("revision")).intValue();
        if (op.equals("checkout")) {
            require(
                    body.keySet().equals(Set.of("operation", "authority_revision", "revision")),
                    "Supply only the reviewed offering and authority revisions");
            ProblemInvestigations.revision(body.get("revision"), liveRevision);
            if (Boolean.TRUE.equals(view.get("busy")))
                throw new Failure(409, "Offering already has a working copy");
            db.update(
                    "UPDATE os_catalog_authority SET revision=revision+1 WHERE offering_id=?", id);
            String copy =
                    CatalogueDrafts.createCopy(
                            db,
                            id,
                            actor,
                            liveRevision,
                            ((Number) live.get("authority_revision")).intValue() + 1);
            CatalogueDrafts.event(db, id, copy, "author_checkout", actor, liveRevision, 1, "");
        } else {
            var entry = view.get("working");
            if (entry == null)
                throw new Failure(
                        409,
                        "Your working copy is unavailable. Ask the publisher to review the"
                            + " checkout.");
            var draft = object(entry);
            String copy = JourneyForms.id(body, "draft_id");
            if (!copy.equals(draft.get("offering_id")))
                throw new Failure(409, "Reload the current working copy");
            int rev = ((Number) draft.get("revision")).intValue();
            ProblemInvestigations.revision(body.get("revision"), rev);
            boolean reviewing = "review".equals(draft.get("state"));
            String reason = "";
            switch (op) {
                case "save" -> {
                    if (reviewing) throw new Failure(409, "Withdraw the review before editing");
                    boolean rename = "name_description".equals(live.get("scope"));
                    var keys =
                            new HashSet<>(
                                    Set.of(
                                            "operation",
                                            "authority_revision",
                                            "draft_id",
                                            "revision",
                                            "description"));
                    if (rename) keys.add("name");
                    require(body.keySet().equals(keys), "Supply only the assigned editable fields");
                    String name =
                            rename
                                    ? WorkJobs.text(body.get("name"), 160)
                                    : draft.get("name").toString();
                    String description = WorkJobs.text(body.get("description"), 4000);
                    db.update(
                            "UPDATE os_offering SET name=?,description=?,revision=revision+1 WHERE"
                                + " offering_id=?",
                            name,
                            description,
                            copy);
                }
                case "submit", "withdraw" -> {
                    require(
                            body.keySet()
                                    .equals(
                                            Set.of(
                                                    "operation",
                                                    "authority_revision",
                                                    "draft_id",
                                                    "revision",
                                                    "reason")),
                            "Supply a reason for the review decision");
                    reason = WorkJobs.text(body.get("reason"), 2000);
                    boolean submitting = op.equals("submit");
                    if (submitting == reviewing)
                        throw new Failure(409, "Review state changed. Reload the working copy.");
                    if (submitting)
                        require(
                                !live.get("name").equals(draft.get("name"))
                                        || !live.get("description")
                                                .equals(draft.get("description")),
                                "Change the name or description before submitting");
                    CatalogueDrafts.reviewState(db, id, copy, submitting ? "review" : "draft");
                }
                default -> throw new Failure(400, "Choose an authoring operation");
            }
            CatalogueDrafts.event(db, id, copy, op, actor, liveRevision, rev, reason);
        }
        return page(db, id);
    }
}
