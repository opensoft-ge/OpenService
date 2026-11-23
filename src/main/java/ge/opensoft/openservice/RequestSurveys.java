package ge.opensoft.openservice;

import static ge.opensoft.openservice.TypedFields.require;
import static ge.opensoft.openservice.Values.*;

import java.sql.SQLException;
import java.util.*;

/** Transactional satisfaction surveys for completed, requester-owned service requests. */
final class RequestSurveys {
  private RequestSurveys() {}

  private static final int PAGE = 25;
  private static final String DEFAULT_QUESTION =
      "How satisfied are you with the fulfillment of this request?";
  private static final String COLUMNS =
      "s.survey_id,s.request_id,s.edition,s.status,s.issued,s.decided,s.rating,s.comments,p.question";
  private static final String SURVEYS =
      " FROM os_request_survey s JOIN os_record r ON r.sys_id=s.request_id JOIN os_survey_policy p"
          + " ON p.edition=s.edition";
  private static final String OWNER =
      SURVEYS
          + " JOIN os_requester_record o ON o.record_id=s.request_id AND o.user_id=s.recipient"
          + " WHERE s.recipient=? AND ";

  private static String columns(Store.Db db) {
    String number = db.postgres ? "r.data->>'number'" : "json_extract(r.data,'$.number')";
    return COLUMNS + ", " + number + " AS request_number";
  }

  static void changed(Store.Db db, Map<String, Object> request, Map<String, Object> before)
      throws SQLException {
    if (!"sc_request".equals(request.get("table"))) return;
    Object previous = before.get("state"), state = object(request.get("data")).get("state");
    if (Objects.equals(previous, state)) return;
    Object id = request.get("sys_id");
    if ("complete".equals(state)) {
      db.update(
          """
INSERT INTO os_request_survey(survey_id,request_id,completion_revision,recipient,edition,status,issued)
SELECT ?,o.record_id,?,o.user_id,p.edition,'pending',?
FROM os_requester_record o CROSS JOIN os_survey_policy p
WHERE o.record_id=? AND p.edition=(SELECT MAX(edition) FROM os_survey_policy) AND p.enabled=1
AND NOT EXISTS(SELECT 1 FROM os_request_survey s WHERE s.request_id=o.record_id AND s.status<>'withdrawn')
ON CONFLICT DO NOTHING
""",
          id(),
          request.get("revision"),
          now(),
          id);
    } else if ("complete".equals(previous)) {
      db.update(
          "UPDATE os_request_survey SET status='withdrawn',decided=? WHERE request_id=? AND"
              + " status='pending'",
          now(),
          id);
    }
  }

  private static Map<String, Object> latest(Store.Db db) throws SQLException {
    var row =
        db.one(
            "SELECT edition,enabled,question FROM os_survey_policy ORDER BY edition DESC LIMIT 1");
    return row == null ? map("edition", 0, "enabled", 0, "question", DEFAULT_QUESTION) : row;
  }

  private static void admin(Store.Db db) throws SQLException {
    Service.requireAccountAdministrator(db, db.viewerId);
    RecordPolicy.read(db, Service.schema(db, "sc_request"));
  }

  static void configure(Store.Db db, Object input) throws SQLException {
    EnterpriseData.lock(db);
    admin(db);
    var previous = latest(db);
    var b = object(input);
    require(
        b.keySet().equals(Set.of("edition", "enabled", "question")),
        "Supply the current edition, enabled flag and rating question");
    ProblemInvestigations.revision(b.get("edition"), previous.get("edition"));
    require(b.get("enabled") instanceof Boolean, "Enabled must be true or false");
    int enabled = Boolean.TRUE.equals(b.get("enabled")) ? 1 : 0;
    String question = WorkJobs.text(b.get("question"), 240).strip();
    if (previous.get("question").equals(question) && previous.get("enabled").equals(enabled))
      return;
    int edition = ((Number) previous.get("edition")).intValue() + 1;
    db.update(
        "INSERT INTO os_survey_policy(edition,enabled,question) VALUES(?,?,?)",
        edition,
        enabled,
        question);
    SecurityEvents.record(
        db,
        db.viewerId,
        db.viewerId,
        "request_survey.configured",
        map("edition", edition, "enabled", enabled));
  }

  private static int offset(Map<String, String> args) {
    return Service.number(args.getOrDefault("offset", "0"), 0, Integer.MAX_VALUE - PAGE);
  }

  private static Map<String, Object> page(Store.Db db, String query, List<Object> args, int offset)
      throws SQLException {
    args.add(PAGE + 1);
    args.add(offset);
    var rows = db.all(query + " LIMIT ? OFFSET ?", args.toArray());
    boolean more = rows.size() > PAGE;
    if (more) rows.removeLast();
    return map("rows", rows, "offset", offset, "limit", PAGE, "more", more);
  }

  private static String recipientScope(Store.Db db, List<Object> bind) throws SQLException {
    var definition = Service.schema(db, "sc_request");
    RecordPolicy.read(db, definition);
    bind.add(db.viewerId);
    if (!FieldAccess.allowed(db, definition, "state")) return OWNER + "1=0";
    return OWNER + RecordAccess.filter(db, "s.request_id", bind);
  }

  static long pendingCount(Store.Db db) throws SQLException {
    var bind = new ArrayList<Object>();
    return db.count(
        "SELECT COUNT(*)" + recipientScope(db, bind) + " AND s.status='pending'", bind.toArray());
  }

  static Map<String, Object> forRequest(Store.Db db, String request) throws SQLException {
    var bind = new ArrayList<Object>();
    String scope = recipientScope(db, bind);
    bind.add(request);
    return db.one(
        "SELECT s.survey_id" + scope + " AND s.request_id=? AND s.status<>'withdrawn'",
        bind.toArray());
  }

  static Map<String, Object> inbox(Store.Db db, Map<String, String> args) throws SQLException {
    require(Set.of("offset").containsAll(args.keySet()), "Use offset only");
    var bind = new ArrayList<Object>();
    String visible = recipientScope(db, bind);
    return page(
        db,
        "SELECT "
            + columns(db)
            + visible
            + " ORDER BY CASE WHEN s.status='pending' THEN 0 ELSE 1 END,s.issued DESC,s.survey_id",
        bind,
        offset(args));
  }

  static Map<String, Object> receipt(Store.Db db, String id) throws SQLException {
    var bind = new ArrayList<Object>();
    String visible = recipientScope(db, bind);
    bind.add(id);
    var row = db.one("SELECT " + columns(db) + visible + " AND s.survey_id=?", bind.toArray());
    if (row == null) throw new Failure(404, "Survey invitation not found");
    return row;
  }

  static Map<String, Object> respond(Store.Db db, String id, Object input) throws SQLException {
    EnterpriseData.lock(db);
    var invitation = receipt(db, id);
    var b = object(input);
    String op = WorkJobs.text(b.get("operation"), 12);
    boolean submit = op.equals("answer");
    require(submit || op.equals("decline"), "Choose answer or decline");
    require(
        (submit ? Set.of("operation", "rating", "comments") : Set.of("operation"))
            .containsAll(b.keySet()),
        "Supply only the fields for this decision");
    Integer rating = null;
    String comments = "";
    if (submit) {
      require(
          b.get("rating") instanceof Integer n && n >= 1 && n <= 5,
          "Choose an integer rating from 1 to 5");
      rating = (Integer) b.get("rating");
      Object optionalComment = b.getOrDefault("comments", "");
      require(
          optionalComment instanceof String text && text.length() <= 1000 && text.indexOf('\0') < 0,
          "Use at most 1000 text characters for comments");
      comments = optionalComment.toString().strip();
    }
    String status = submit ? "answered" : "declined";
    int changed =
        db.update(
            "UPDATE os_request_survey SET status=?,rating=?,comments=?,decided=? WHERE survey_id=?"
                + " AND status='pending'",
            status,
            rating,
            comments,
            now(),
            id);
    if (changed == 0) {
      var finalReceipt = receipt(db, id);
      if (status.equals(finalReceipt.get("status"))
          && Objects.equals(rating, finalReceipt.get("rating"))
          && comments.equals(finalReceipt.get("comments"))) return finalReceipt;
      throw new Failure(409, "This survey is no longer awaiting a response");
    }
    SecurityEvents.record(
        db,
        db.viewerId,
        db.viewerId,
        "request_survey." + status,
        map(
            "survey_id",
            id,
            "request_id",
            invitation.get("request_id"),
            "edition",
            invitation.get("edition")));
    return receipt(db, id);
  }

  static Map<String, Object> report(Store.Db db, Map<String, String> args) throws SQLException {
    admin(db);
    require(Set.of("edition", "offset").containsAll(args.keySet()), "Use edition and offset only");
    var policy = latest(db);
    int edition =
        Service.number(
            args.getOrDefault("edition", policy.get("edition").toString()),
            0,
            ((Number) policy.get("edition")).intValue());
    var selected =
        edition == 0
            ? map("edition", 0, "enabled", 0, "question", DEFAULT_QUESTION)
            : db.one(
                "SELECT edition,enabled,question FROM os_survey_policy WHERE edition=?", edition);
    var counts = map("pending", 0L, "answered", 0L, "declined", 0L, "withdrawn", 0L);
    var histogram = new LinkedHashMap<Integer, Long>();
    for (int i = 1; i <= 5; i++) histogram.put(i, 0L);
    long points = 0;
    for (var row :
        db.all(
            "SELECT status,rating,COUNT(*) AS total FROM os_request_survey WHERE edition=? GROUP BY"
                + " status,rating",
            edition)) {
      String status = row.get("status").toString();
      long count = ((Number) row.get("total")).longValue();
      counts.put(status, ((Number) counts.get(status)).longValue() + count);
      if (status.equals("answered")) {
        int rating = ((Number) row.get("rating")).intValue();
        histogram.put(rating, count);
        points += rating * count;
      }
    }
    long answered = (long) counts.get("answered"),
        eligible = answered + (long) counts.get("declined") + (long) counts.get("pending");
    var feedback =
        page(
            db,
            "SELECT "
                + columns(db)
                + SURVEYS
                + " WHERE s.edition=? AND s.status='answered' ORDER BY s.decided DESC,s.survey_id",
            new ArrayList<>(List.of(edition)),
            offset(args));
    return map(
        "policy",
        policy,
        "selected",
        selected,
        "counts",
        counts,
        "eligible",
        eligible,
        "ratings",
        histogram,
        "response_percent",
        eligible == 0 ? null : Math.round(1000.0 * answered / eligible) / 10.0,
        "mean",
        answered == 0 ? null : Math.round(100.0 * points / answered) / 100.0,
        "feedback",
        feedback);
  }
}
