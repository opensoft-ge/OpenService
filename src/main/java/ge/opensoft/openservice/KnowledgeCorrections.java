package ge.opensoft.openservice;

import static ge.opensoft.openservice.TypedFields.require;
import static ge.opensoft.openservice.Values.*;

import java.sql.SQLException;
import java.util.*;

/** Editorial ownership and reader-visible decisions for a specific article feedback revision. */
final class KnowledgeCorrections {
    private static final int PAGE_SIZE = 50;
    private static final String SOURCE =
            " FROM os_knowledge_correction t JOIN os_knowledge_feedback f ON"
                    + " f.feedback_id=t.feedback_id JOIN os_record r ON r.sys_id=f.article_id AND"
                    + " r.\"table\"='kb_knowledge' JOIN os_publication original ON"
                    + " original.article_id=f.article_id AND original.version=f.version";

    private static final String PUBLICATION =
            " JOIN os_publication live ON live.article_id=f.article_id AND live.version=(SELECT"
                + " MAX(p.version) FROM os_publication p WHERE p.article_id=f.article_id) LEFT JOIN"
                + " os_publication rejected ON rejected.article_id=f.article_id AND"
                + " rejected.version=t.rejected_version";
    // Use the identical publication test in the work queue and at the moment an editor submits.
    private static final String AVAILABLE =
            "live.retired=0 AND NOT EXISTS (SELECT 1 FROM os_record_access a WHERE"
                + " a.record_id=f.article_id AND a.visibility<>'workspace')";
    private static final String CANDIDATE =
            "CASE WHEN "
                    + AVAILABLE
                    + " AND live.version>f.version AND live.version>t.rejected_version AND"
                    + " (live.title<>original.title OR live.content<>original.content) AND"
                    + " (rejected.version IS NULL OR live.title<>rejected.title OR"
                    + " live.content<>rejected.content) THEN live.version ELSE 0 END AS"
                    + " correction_version";

    private KnowledgeCorrections() {}

    static void submitted(Store.Db db, String feedback, boolean helpful) throws SQLException {
        if (helpful) {
            db.update(
                    "UPDATE os_knowledge_correction SET"
                        + " state='withdrawn',owner_id='',response='',fixed_version=0,reader_note='',rejected_version=0,revision=revision+1"
                        + " WHERE feedback_id=?",
                    feedback);
        } else {
            db.update(
                    "INSERT INTO os_knowledge_correction(feedback_id) VALUES(?) ON"
                        + " CONFLICT(feedback_id) DO UPDATE SET"
                        + " state='open',owner_id='',response='',fixed_version=0,reader_note='',rejected_version=0,revision=os_knowledge_correction.revision+1",
                    feedback);
        }
    }

    static List<Map<String, Object>> receipts(Store.Db db, String article, int offset)
            throws SQLException {
        return db.all(
                "SELECT t.feedback_id,t.revision,f.version AS"
                    + " source_version,t.state,t.response,t.fixed_version,t.reader_note FROM"
                    + " os_knowledge_feedback f JOIN os_knowledge_correction t ON"
                    + " t.feedback_id=f.feedback_id WHERE f.article_id=? AND f.user_id=? ORDER BY"
                    + " f.version DESC LIMIT 21 OFFSET ?",
                article,
                db.viewerId,
                offset);
    }

    private static void editorialAccess(Store.Db db) throws SQLException {
        Service.requireAccountAdministrator(db, db.viewerId);
        RecordPolicy.read(db, Service.schema(db, "kb_knowledge"));
    }

    static Map<String, Object> queue(Store.Db db, Map<String, String> args) throws SQLException {
        editorialAccess(db);
        require(Set.of("offset").containsAll(args.keySet()), "Use offset only");
        int offset =
                Service.number(args.getOrDefault("offset", "0"), 0, Integer.MAX_VALUE - PAGE_SIZE);
        String open =
                SOURCE
                        + PUBLICATION
                        + " LEFT JOIN os_user u ON u.user_id=t.owner_id WHERE t.state IN"
                        + " ('open','working')";
        var tasks =
                db.all(
                        "SELECT"
                            + " t.feedback_id,t.state,t.revision,t.owner_id,t.reader_note,t.rejected_version,COALESCE(u.name,'')"
                            + " AS owner_name,f.article_id,f.version AS"
                            + " source_version,f.details,original.title,CASE WHEN "
                                + AVAILABLE
                                + " THEN 1 ELSE 0 END AS published_available,"
                                + CANDIDATE
                                + open
                                + " ORDER BY f.updated_at,f.feedback_id LIMIT ? OFFSET ?",
                        PAGE_SIZE,
                        offset);
        return map(
                "tasks",
                tasks,
                "offset",
                offset,
                "limit",
                PAGE_SIZE,
                "total",
                db.count("SELECT COUNT(*)" + open),
                "viewer_id",
                db.viewerId);
    }

    static void act(Store.Db db, Map<String, Object> input) throws SQLException {
        EnterpriseData.lock(db);
        editorialAccess(db);
        String op = WorkJobs.text(input.get("operation"), 16);
        Set<String> keys =
                switch (op) {
                    case "claim", "release" -> Set.of("operation", "feedback_id", "revision");
                    case "decline" -> Set.of("operation", "feedback_id", "revision", "response");
                    case "address" ->
                            Set.of("operation", "feedback_id", "revision", "response", "version");
                    default -> throw new Failure(400, "Choose a correction action");
                };
        require(
                input.keySet().equals(keys),
                "Supply only the fields required for this correction action");
        String id = JourneyForms.id(input, "feedback_id");
        int revision =
                Service.number(Objects.toString(input.get("revision")), 1, Integer.MAX_VALUE);
        var task =
                db.one(
                        "SELECT t.*,f.article_id,"
                                + CANDIDATE
                                + SOURCE
                                + PUBLICATION
                                + " WHERE t.feedback_id=?",
                        id);
        if (task == null) throw new Failure(404, "Feedback task not found");
        if (((Number) task.get("revision")).intValue() != revision)
            throw new Failure(409, "Feedback changed; reload the queue");
        String article = task.get("article_id").toString(),
                state = task.get("state").toString(),
                owner = task.get("owner_id").toString();
        String response = task.get("response").toString();
        int fixed = ((Number) task.get("fixed_version")).intValue();
        if (op.equals("claim")) {
            if (!state.equals("open")) throw new Failure(409, "Claim an open correction");
            state = "working";
            owner = db.viewerId;
        } else {
            if (!state.equals("working"))
                throw new Failure(409, "An editor must first claim the correction");
            if (op.equals("release")) {
                state = "open";
                owner = "";
            } else {
                if (!owner.equals(db.viewerId))
                    throw new Failure(403, "Only the current editor can finish this correction");
                response = WorkJobs.text(input.get("response"), 2000);
                if (op.equals("address")) {
                    fixed =
                            Service.number(
                                    Objects.toString(input.get("version")), 1, Integer.MAX_VALUE);
                    if (!task.get("correction_version").equals(fixed))
                        throw new Failure(
                                409,
                                "Review a changed, current publication before addressing feedback");
                    state = "addressed";
                } else {
                    state = "declined";
                    fixed = 0;
                }
                db.update(
                        "UPDATE os_knowledge_feedback SET reviewed=1,reviewer_id=? WHERE"
                                + " feedback_id=? AND reviewed=0",
                        db.viewerId,
                        id);
            }
        }
        db.update(
                "UPDATE os_knowledge_correction SET"
                        + " state=?,owner_id=?,response=?,fixed_version=?,revision=revision+1 WHERE"
                        + " feedback_id=?",
                state,
                owner,
                response,
                fixed,
                id);
        SecurityEvents.record(
                db,
                db.viewerId,
                db.viewerId,
                "knowledge.correction_" + op,
                map(
                        "article_id",
                        article,
                        "feedback_id",
                        id,
                        "revision",
                        revision,
                        "state",
                        state,
                        "version",
                        fixed));
    }

    static Map<String, Object> respond(Store.Db db, String article, Map<String, Object> input)
            throws SQLException {
        EnterpriseData.lock(db);
        var page = KnowledgeFeedback.page(db, article);
        String op = WorkJobs.text(input.get("operation"), 20);
        boolean accept = op.equals("accept_correction");
        require(accept || op.equals("reopen_correction"), "Choose accept or request more work");
        require(
                input.keySet()
                        .equals(
                                accept
                                        ? Set.of("operation", "feedback_id", "revision")
                                        : Set.of("operation", "feedback_id", "revision", "reason")),
                "Supply the correction and its reviewed revision");
        String id = JourneyForms.id(input, "feedback_id");
        int revision =
                Service.number(Objects.toString(input.get("revision")), 1, Integer.MAX_VALUE);
        var task =
                db.one(
                        "SELECT t.* FROM os_knowledge_correction t JOIN os_knowledge_feedback f ON"
                            + " t.feedback_id=f.feedback_id WHERE t.feedback_id=? AND"
                            + " f.article_id=? AND f.user_id=?",
                        id,
                        article,
                        db.viewerId);
        if (task == null) throw new Failure(404, "Correction receipt not found");
        if (!task.get("revision").equals(revision) || !"addressed".equals(task.get("state")))
            throw new Failure(409, "The correction has changed; review the current receipt");
        if (accept) {
            if (!object(page.get("article")).get("version").equals(task.get("fixed_version")))
                throw new Failure(
                        409, "The published article has changed; ask the editor to review it");
            db.update(
                    "UPDATE os_knowledge_correction SET state='accepted',revision=revision+1 WHERE"
                        + " feedback_id=?",
                    id);
        } else {
            String reason = WorkJobs.text(input.get("reason"), 2000);
            db.update(
                    "UPDATE os_knowledge_correction SET"
                        + " state='open',owner_id='',reader_note=?,rejected_version=fixed_version,revision=revision+1"
                        + " WHERE feedback_id=?",
                    reason,
                    id);
        }
        SecurityEvents.record(
                db,
                db.viewerId,
                db.viewerId,
                "knowledge.correction_" + (accept ? "accepted" : "reopened"),
                map(
                        "article_id",
                        article,
                        "feedback_id",
                        id,
                        "version",
                        task.get("fixed_version"),
                        "revision",
                        revision));
        return KnowledgeFeedback.page(db, article);
    }
}
