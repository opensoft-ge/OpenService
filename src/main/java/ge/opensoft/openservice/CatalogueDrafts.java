package ge.opensoft.openservice;

import static ge.opensoft.openservice.TypedFields.require;
import static ge.opensoft.openservice.Values.*;

import java.sql.SQLException;
import java.util.*;

/**
 * A working copy is an inactive native offering, so its editors and preview use the ordering
 * schema.
 */
final class CatalogueDrafts {
    private CatalogueDrafts() {}

    static Map<String, Object> checkout(Store.Db db, String id) throws SQLException {
        var row = db.one("SELECT * FROM os_catalog_draft WHERE live_id=? OR draft_id=?", id, id);
        if (row != null) row.put("owned", db.viewerId.equals(row.get("owner_id")));
        return row;
    }

    static Map<String, Object> editable(Store.Db db, String id, boolean activating)
            throws SQLException {
        var item = Catalogue.find(db, id, true);
        var draft = checkout(db, id);
        if (draft == null) return item;
        if (id.equals(draft.get("live_id")))
            throw new Failure(409, "Edit the working copy while this offering is checked out");
        if (!db.viewerId.equals(draft.get("owner_id")))
            throw new Failure(403, "Only the author can edit this working copy");
        if (!"draft".equals(draft.get("state")))
            throw new Failure(409, "Withdraw the review before making changes");
        require(!activating, "A working copy stays inactive until it is published");
        return item;
    }

    private static Map<String, Object> version(Store.Db db, String id) throws SQLException {
        var item = Catalogue.find(db, id, true);
        item.put("audience", CatalogueEligibility.groupName(db, item.get("group_id").toString()));
        item.put("team", CatalogueRouting.name(db, item.get("fulfilment_group_id").toString()));
        var workflow = CatalogueWorkflows.configuration(db, id);
        for (var step : objects(workflow.get("steps")))
            step.put("team", CatalogueRouting.name(db, step.get("group_id").toString()));
        item.put("workflow", workflow);
        return item;
    }

    static Map<String, Object> page(Store.Db db, String id) throws SQLException {
        Service.requireAccountAdministrator(db, db.viewerId);
        var live = version(db, id);
        var draft = checkout(db, id);
        Map<String, Object> working = null;
        if (draft != null) {
            if (!id.equals(draft.get("live_id")))
                throw new Failure(404, "Open the release on the original offering");
            working = version(db, draft.get("draft_id").toString());
            draft.put("authorized", CatalogueAuthors.authorized(db, id, draft));
        }
        return map(
                "live",
                live,
                "checkout",
                draft,
                "working",
                working,
                "history",
                db.all(
                        "SELECT"
                            + " seq,operation,actor_name,live_revision,draft_revision,reason,occurred"
                            + " FROM os_catalog_release_event WHERE live_id=? ORDER BY seq DESC"
                            + " LIMIT 50",
                        id));
    }

    private static void copyWorkflow(Store.Db db, String from, String to) throws SQLException {
        db.update(
                "INSERT INTO os_catalog_workflow(offering_id,enabled,steps) SELECT ?,enabled,steps"
                        + " FROM os_catalog_workflow WHERE offering_id=?",
                to,
                from);
    }

    private static void removeWorkingCopy(Store.Db db, String copy) throws SQLException {
        db.update("DELETE FROM os_catalog_workflow WHERE offering_id=?", copy);
        db.update("DELETE FROM os_catalog_draft WHERE draft_id=?", copy);
        db.update("DELETE FROM os_offering WHERE offering_id=?", copy);
    }

    private static void validateDependencies(Store.Db db, Map<String, Object> working)
            throws SQLException {
        for (String field : List.of("group_id", "fulfilment_group_id")) {
            String group = working.get(field).toString();
            if (!group.isEmpty()) Service.readRecord(db, "sys_user_group", group);
        }
        var workflow = object(working.get("workflow"));
        if (((Number) workflow.get("enabled")).intValue() == 1) {
            CatalogueWorkflows.lifecycle(db);
            for (var step : objects(workflow.get("steps")))
                Service.readRecord(db, "sys_user_group", step.get("group_id").toString());
        }
    }

    static String createCopy(
            Store.Db db, String id, Map<String, Object> actor, int liveRevision, int grantRevision)
            throws SQLException {
        String copy = id();
        db.update(
                "INSERT INTO"
                    + " os_offering(offering_id,name,description,active,revision,group_id,fulfilment_group_id,questions)"
                    + " SELECT ?,name,description,0,1,group_id,fulfilment_group_id,questions FROM"
                    + " os_offering WHERE offering_id=?",
                copy,
                id);
        copyWorkflow(db, id, copy);
        db.update(
                "INSERT INTO"
                    + " os_catalog_draft(live_id,draft_id,base_revision,owner_id,owner_name,state,delegated_revision)"
                    + " VALUES(?,?,?,?,?,'draft',?)",
                id,
                copy,
                liveRevision,
                db.viewerId,
                actor.get("name"),
                grantRevision);
        return copy;
    }

    static void reviewState(Store.Db db, String id, String copy, String state) throws SQLException {
        db.update("UPDATE os_catalog_draft SET state=? WHERE live_id=?", state, id);
        db.update("UPDATE os_offering SET revision=revision+1 WHERE offering_id=?", copy);
    }

    static void event(
            Store.Db db,
            String id,
            String copy,
            String op,
            Map<String, Object> actor,
            int liveRevision,
            int revision,
            String reason)
            throws SQLException {
        db.update(
                "INSERT INTO"
                    + " os_catalog_release_event(live_id,seq,draft_id,operation,actor_id,actor_name,live_revision,draft_revision,reason,occurred)"
                    + " SELECT ?,COALESCE(MAX(seq),0)+1,?,?,?,?,?,?,?,? FROM"
                    + " os_catalog_release_event WHERE live_id=?",
                id,
                copy,
                op,
                db.viewerId,
                actor.get("name"),
                liveRevision,
                revision,
                reason,
                now(),
                id);
        SecurityEvents.record(
                db,
                db.viewerId,
                db.viewerId,
                "catalogue.release_" + op,
                map("offering_id", id, "draft_id", copy, "offering_revision", liveRevision));
    }

    static Map<String, Object> command(
            Store.Db db, String id, Map<String, Object> actor, Object input) throws SQLException {
        EnterpriseData.lock(db);
        Authentication.requireCurrent(db, actor);
        var view = page(db, id);
        var body = object(input);
        String op = WorkJobs.text(body.get("operation"), 16);
        var live = object(view.get("live"));
        var draft = view.get("checkout");
        int liveRevision = ((Number) live.get("revision")).intValue();
        String copy, reason;
        int revision;
        if ("checkout".equals(op)) {
            require(
                    body.keySet().equals(Set.of("operation", "revision")),
                    "Provide the offering revision");
            ProblemInvestigations.revision(body.get("revision"), liveRevision);
            if (draft != null) throw new Failure(409, "A working copy already exists");
            copy = createCopy(db, id, actor, liveRevision, 0);
            reason = "";
            revision = 1;
        } else {
            if (draft == null)
                throw new Failure(
                        409, "Reload the release; this working copy is no longer current");
            var info = object(draft);
            copy = info.get("draft_id").toString();
            if (!copy.equals(JourneyForms.id(body, "draft_id")))
                throw new Failure(409, "Reload the current working copy");
            var working = object(view.get("working"));
            revision = ((Number) working.get("revision")).intValue();
            ProblemInvestigations.revision(body.get("revision"), revision);
            if ("preview".equals(op)) {
                require(
                        Set.of("operation", "draft_id", "revision", "answers")
                                .containsAll(body.keySet()),
                        "Provide only preview answers");
                var answers = CatalogueQuestions.input(body.getOrDefault("answers", Map.of()));
                view.put("preview", CatalogueQuestions.snapshot(db, working, answers));
                return view;
            }
            require(
                    body.keySet().equals(Set.of("operation", "draft_id", "revision", "reason")),
                    "Provide a decision reason and working copy revision");
            reason = WorkJobs.text(body.get("reason"), 2000);
            boolean owner = db.viewerId.equals(info.get("owner_id"));
            boolean review = "review".equals(info.get("state"));
            switch (op) {
                case "submit", "withdraw" -> {
                    if (!owner)
                        throw new Failure(403, "Only the author can submit or withdraw the review");
                    boolean submitting = "submit".equals(op);
                    if (review == submitting)
                        throw new Failure(409, "The working copy is in a different review state");
                    if (submitting) validateDependencies(db, working);
                    reviewState(db, id, copy, submitting ? "review" : "draft");
                }
                case "publish", "return" -> {
                    if (owner)
                        throw new Failure(
                                403, "An independent administrator must decide the review");
                    if (!review) throw new Failure(409, "Submit the working copy for review first");
                    if ("return".equals(op)) {
                        db.update("UPDATE os_catalog_draft SET state='draft' WHERE live_id=?", id);
                        db.update(
                                "UPDATE os_offering SET revision=revision+1 WHERE offering_id=?",
                                copy);
                    } else {
                        if (!Boolean.TRUE.equals(info.get("authorized")))
                            throw new Failure(
                                    409,
                                    "Authoring authority changed. Discard this working copy and"
                                        + " request a new review.");
                        validateDependencies(db, working);
                        ProblemInvestigations.revision(info.get("base_revision"), liveRevision);
                        db.update(
                                "UPDATE os_offering SET"
                                    + " name=?,description=?,active=1,questions=?,group_id=?,fulfilment_group_id=?,revision=revision+1"
                                    + " WHERE offering_id=?",
                                working.get("name"),
                                working.get("description"),
                                JSON.writeValueAsString(working.get("questions")),
                                working.get("group_id"),
                                working.get("fulfilment_group_id"),
                                id);
                        db.update("DELETE FROM os_catalog_workflow WHERE offering_id=?", id);
                        copyWorkflow(db, copy, id);
                        removeWorkingCopy(db, copy);
                        liveRevision++;
                    }
                }
                case "discard" -> {
                    // A second administrator can release a checkout if its owner has left.
                    removeWorkingCopy(db, copy);
                }
                default -> throw new Failure(400, "Unknown release operation");
            }
        }
        event(db, id, copy, op, actor, liveRevision, revision, reason);
        return page(db, id);
    }
}
