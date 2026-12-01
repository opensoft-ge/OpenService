package ge.opensoft.openservice;

import static ge.opensoft.openservice.TypedFields.require;
import static ge.opensoft.openservice.Values.*;

import java.sql.SQLException;
import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.*;
import org.apache.commons.codec.digest.DigestUtils;

/** Transactional satisfaction surveys for completed, requester-owned service requests. */
final class RequestSurveys {
  private RequestSurveys() {}

  private static final int PAGE = 25;
  private static final String DEFAULT_QUESTION =
      "How satisfied are you with the fulfillment of this request?";
  private static final Set<String> SETTINGS =
      Set.of(
          "edition",
          "enabled",
          "question",
          "questions",
          "probability",
          "repeat_days",
          "email",
          "manager_group");
  private static final Set<String> TYPES = Set.of("rating", "yes_no", "text");
  private static final String POLICY =
      "SELECT edition,enabled,question,questions,probability,repeat_days,email,manager_group FROM"
          + " os_survey_policy";
  private static final String COLUMNS =
      "s.survey_id,s.request_id,s.edition,s.status,s.issued,s.decided,s.rating,s.comments,"
          + "s.answers,p.question,p.questions";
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

  private static List<Object> list(Object json) {
    return JSON.readValue(json.toString(), List.class);
  }

  private static Map<String, Object> decode(Map<String, Object> row) {
    row.put("questions", list(row.get("questions")));
    if (row.containsKey("answers")) row.put("answers", list(row.get("answers")));
    return row;
  }

  static void changed(Store.Db db, Map<String, Object> request, Map<String, Object> before)
      throws SQLException {
    if (!"sc_request".equals(request.get("table"))) return;
    Object previous = before.get("state"), state = object(request.get("data")).get("state");
    if (Objects.equals(previous, state)) return;
    Object id = request.get("sys_id");
    if ("complete".equals(state)) issue(db, id, request.get("revision"));
    else if ("complete".equals(previous)) {
      db.update(
          "UPDATE os_request_survey SET status='withdrawn',decided=? WHERE request_id=? AND"
              + " status='pending'",
          now(),
          id);
    }
  }

  private static void issue(Store.Db db, Object id, Object revision) throws SQLException {
    var policy = latest(db);
    var owner = db.one("SELECT user_id FROM os_requester_record WHERE record_id=?", id);
    if (owner == null
        || policy.get("enabled").equals(0)
        || db.count(
                "SELECT COUNT(*) FROM os_request_survey WHERE request_id=? AND status<>'withdrawn'",
                id)
            > 0) return;
    // The draw depends only on the request and edition, so completing it again cannot re-roll it.
    long draw =
        Long.parseLong(DigestUtils.sha256Hex(id + ":" + policy.get("edition")).substring(0, 8), 16)
            % 100;
    int days = ((Number) policy.get("repeat_days")).intValue();
    if (draw >= ((Number) policy.get("probability")).intValue()
        || days > 0
            && db.count(
                    "SELECT COUNT(*) FROM os_request_survey WHERE recipient=? AND"
                        + " status<>'withdrawn' AND issued>?",
                    owner.get("user_id"),
                    DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")
                        .withZone(ZoneOffset.UTC)
                        .format(Instant.now().minus(Duration.ofDays(days))))
                > 0) return;
    db.update(
        "INSERT INTO"
            + " os_request_survey(survey_id,request_id,completion_revision,recipient,edition,status,issued,email)"
            + " VALUES(?,?,?,?,?,'pending',?,?) ON CONFLICT DO NOTHING",
        id(),
        id,
        revision,
        owner.get("user_id"),
        policy.get("edition"),
        now(),
        policy.get("email").equals(1) ? "pending" : "none");
  }

  private static Map<String, Object> latest(Store.Db db) throws SQLException {
    var row = db.one(POLICY + " ORDER BY edition DESC LIMIT 1");
    return row == null ? policy(0) : decode(row);
  }

  private static Map<String, Object> policy(int edition) {
    return map(
        "edition",
        edition,
        "enabled",
        0,
        "question",
        DEFAULT_QUESTION,
        "questions",
        List.of(),
        "probability",
        100,
        "repeat_days",
        0,
        "email",
        0,
        "manager_group",
        "");
  }

  private static boolean administrator(Store.Db db) throws SQLException {
    return db.count(
            "SELECT COUNT(*) FROM os_user WHERE user_id=? AND active=1 AND role='admin'",
            db.viewerId)
        == 1;
  }

  private static boolean manager(Store.Db db, Map<String, Object> policy) throws SQLException {
    return administrator(db)
        || GroupApprovals.member(db, policy.get("manager_group").toString(), db.viewerId);
  }

  /** Whether the viewer may run the request survey: an administrator or a current manager-group member. */
  static boolean canManage(Store.Db db) throws SQLException {
    return manager(db, latest(db));
  }

  private static Map<String, Object> manage(Store.Db db) throws SQLException {
    var policy = latest(db);
    if (!manager(db, policy)) throw new Failure(403, "Survey manager access required");
    RecordPolicy.read(db, Service.schema(db, "sc_request"));
    return policy;
  }

  private static int whole(Object value, int minimum, int maximum, String message) {
    require(value instanceof Integer n && n >= minimum && n <= maximum, message);
    return (Integer) value;
  }

  private static List<Map<String, Object>> questions(Object value) {
    require(value instanceof List<?> items && items.size() <= 9, "Add at most 9 further questions");
    var result = new ArrayList<Map<String, Object>>();
    for (Object item : (List<?>) value) {
      var question = object(item);
      require(
          question.keySet().equals(Set.of("text", "type", "mandatory"))
              && question.get("type") instanceof String type
              && TYPES.contains(type)
              && question.get("mandatory") instanceof Boolean,
          "Give each question text, a type of rating, yes_no or text, and a mandatory flag");
      result.add(
          map(
              "text",
              WorkJobs.text(question.get("text"), 240).strip(),
              "type",
              question.get("type"),
              "mandatory",
              question.get("mandatory")));
    }
    return result;
  }

  static void configure(Store.Db db, Object input) throws SQLException {
    EnterpriseData.lock(db);
    var previous = manage(db);
    var b = object(input);
    require(
        b.keySet().containsAll(Set.of("edition", "enabled", "question"))
            && SETTINGS.containsAll(b.keySet()),
        "Supply the current edition, enabled flag and rating question, and only supported"
            + " survey settings");
    ProblemInvestigations.revision(b.get("edition"), previous.get("edition"));
    require(b.get("enabled") instanceof Boolean, "Enabled must be true or false");
    require(
        b.getOrDefault("email", false) instanceof Boolean, "Email must be true or false");
    // Settings left out keep the previous edition's value.
    var next =
        map(
            "enabled",
            Boolean.TRUE.equals(b.get("enabled")) ? 1 : 0,
            "question",
            WorkJobs.text(b.get("question"), 240).strip(),
            "questions",
            b.containsKey("questions") ? questions(b.get("questions")) : previous.get("questions"),
            "probability",
            whole(
                b.getOrDefault("probability", previous.get("probability")),
                1,
                100,
                "Use a sampling probability from 1 to 100 percent"),
            "repeat_days",
            whole(
                b.getOrDefault("repeat_days", previous.get("repeat_days")),
                0,
                365,
                "Use a repeat interval from 0 to 365 days"),
            "email",
            b.containsKey("email") ? (Boolean.TRUE.equals(b.get("email")) ? 1 : 0) : previous.get("email"),
            "manager_group",
            b.getOrDefault("manager_group", previous.get("manager_group")));
    Object group = next.get("manager_group");
    require(
        group instanceof String g
            && (g.equals(previous.get("manager_group"))
                || g.isEmpty()
                || db.count(
                        "SELECT COUNT(*) FROM os_record WHERE sys_id=? AND"
                            + " \"table\"='sys_user_group'",
                        g)
                    == 1),
        "Choose an existing group for survey managers");
    if (!group.equals(previous.get("manager_group")) && !administrator(db))
      throw new Failure(403, "Only an administrator can change the survey managers");
    if (next.get("email").equals(1) && previous.get("email").equals(0) && !db.emailDelivery)
      throw new Failure(409, "Email delivery is not enabled");
    var current = new LinkedHashMap<>(previous);
    current.remove("edition");
    if (current.equals(next)) return;
    int edition = ((Number) previous.get("edition")).intValue() + 1;
    db.update(
        "INSERT INTO"
            + " os_survey_policy(edition,enabled,question,questions,probability,repeat_days,email,manager_group)"
            + " VALUES(?,?,?,?,?,?,?,?)",
        edition,
        next.get("enabled"),
        next.get("question"),
        JSON.writeValueAsString(next.get("questions")),
        next.get("probability"),
        next.get("repeat_days"),
        next.get("email"),
        group);
    SecurityEvents.record(
        db,
        db.viewerId,
        db.viewerId,
        "request_survey.configured",
        map(
            "edition",
            edition,
            "enabled",
            next.get("enabled"),
            "questions",
            ((List<?>) next.get("questions")).size(),
            "probability",
            next.get("probability"),
            "repeat_days",
            next.get("repeat_days"),
            "email",
            next.get("email"),
            "manager_group",
            group));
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
    rows.forEach(RequestSurveys::decode);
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
    return decode(row);
  }

  /** Validated answers to the edition's further questions, in order; null marks a skipped optional one. */
  private static List<Object> answers(List<Map<String, Object>> questions, Object value) {
    List<?> given = value == null ? Collections.nCopies(questions.size(), null) : null;
    if (value instanceof List<?> items) given = items;
    require(
        given != null && given.size() == questions.size(),
        "Answer each further question in order, using null to skip an optional one");
    var result = new ArrayList<Object>();
    for (int i = 0; i < questions.size(); i++) {
      var question = questions.get(i);
      Object answer = given.get(i) instanceof String text ? text.strip() : given.get(i);
      boolean blank = answer == null || "".equals(answer);
      require(!blank || Boolean.FALSE.equals(question.get("mandatory")), "Answer every required question");
      require(
          blank
              || switch (question.get("type").toString()) {
                case "rating" -> answer instanceof Integer n && n >= 1 && n <= 5;
                case "yes_no" -> answer instanceof Boolean;
                default -> answer instanceof String text && text.length() <= 1000 && text.indexOf('\0') < 0;
              },
          "Question " + (i + 2) + " needs a valid answer");
      result.add(blank ? null : answer);
    }
    return result;
  }

  static Map<String, Object> respond(Store.Db db, String id, Object input) throws SQLException {
    EnterpriseData.lock(db);
    var invitation = receipt(db, id);
    var b = object(input);
    String op = WorkJobs.text(b.get("operation"), 12);
    boolean submit = op.equals("answer");
    require(submit || op.equals("decline"), "Choose answer or decline");
    require(
        (submit ? Set.of("operation", "rating", "comments", "answers") : Set.of("operation"))
            .containsAll(b.keySet()),
        "Supply only the fields for this decision");
    Integer rating = null;
    String comments = "";
    List<Object> answers = List.of();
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
      answers = answers(objects(invitation.get("questions")), b.get("answers"));
    }
    String status = submit ? "answered" : "declined";
    int changed =
        db.update(
            "UPDATE os_request_survey SET status=?,rating=?,comments=?,answers=?,decided=? WHERE"
                + " survey_id=? AND status='pending'",
            status,
            rating,
            comments,
            JSON.writeValueAsString(answers),
            now(),
            id);
    if (changed == 0) {
      var finalReceipt = receipt(db, id);
      if (status.equals(finalReceipt.get("status"))
          && Objects.equals(rating, finalReceipt.get("rating"))
          && comments.equals(finalReceipt.get("comments"))
          && answers.equals(finalReceipt.get("answers"))) return finalReceipt;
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

  /** The manager-visible email state; a queued job reports its outbox state, or "retained" once retention removed it. */
  private static String email(Object stored, Object job) {
    return !"queued".equals(stored) ? stored.toString() : job == null ? "retained" : job.toString();
  }

  /** Per-question totals for the edition's further questions. */
  private static List<Map<String, Object>> summary(
      Store.Db db, int edition, List<Map<String, Object>> questions) throws SQLException {
    var summary = new ArrayList<Map<String, Object>>();
    for (var question : questions) {
      var entry = new LinkedHashMap<String, Object>(question);
      entry.put("answered", 0L);
      if (question.get("type").equals("rating")) {
        var histogram = new LinkedHashMap<Integer, Long>();
        for (int i = 1; i <= 5; i++) histogram.put(i, 0L);
        entry.put("ratings", histogram);
      } else if (question.get("type").equals("yes_no")) {
        entry.put("yes", 0L);
        entry.put("no", 0L);
      }
      summary.add(entry);
    }
    // shortcut: totals stream the edition's answered rows in Java; move to SQL JSON aggregation if
    // one edition collects hundreds of thousands of answers.
    for (var row :
        db.all(
            "SELECT answers FROM os_request_survey WHERE edition=? AND status='answered'",
            edition)) {
      var given = list(row.get("answers"));
      for (int i = 0; i < summary.size(); i++) {
        Object answer = given.get(i);
        if (answer == null) continue;
        var entry = summary.get(i);
        entry.merge("answered", 1L, (a, b) -> (Long) a + (Long) b);
        if (answer instanceof Integer rating)
          ((Map<Integer, Long>) entry.get("ratings")).merge(rating, 1L, Long::sum);
        else if (answer instanceof Boolean yes)
          entry.merge(yes ? "yes" : "no", 1L, (a, b) -> (Long) a + (Long) b);
      }
    }
    for (var entry : summary) {
      if (!(entry.get("ratings") instanceof Map<?, ?> ratings)) continue;
      long answered = (Long) entry.get("answered"), points = 0;
      for (var bucket : ratings.entrySet())
        points += (Integer) bucket.getKey() * (Long) bucket.getValue();
      entry.put("mean", answered == 0 ? null : Math.round(100.0 * points / answered) / 100.0);
    }
    return summary;
  }

  static Map<String, Object> report(Store.Db db, Map<String, String> args) throws SQLException {
    var policy = manage(db);
    require(Set.of("edition", "offset").containsAll(args.keySet()), "Use edition and offset only");
    int edition =
        Service.number(
            args.getOrDefault("edition", policy.get("edition").toString()),
            0,
            ((Number) policy.get("edition")).intValue());
    var selected = edition == 0 ? policy(0) : decode(db.one(POLICY + " WHERE edition=?", edition));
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
    var email = new TreeMap<String, Long>();
    for (var row :
        db.all(
            "SELECT s.email,o.state,COUNT(*) AS total FROM os_request_survey s LEFT JOIN os_outbox o"
                + " ON o.job_id=s.job_id WHERE s.edition=? GROUP BY s.email,o.state",
            edition))
      email.merge(
          email(row.get("email"), row.get("state")),
          ((Number) row.get("total")).longValue(),
          Long::sum);
    long answered = (long) counts.get("answered"),
        eligible = answered + (long) counts.get("declined") + (long) counts.get("pending");
    // Totals cover the whole edition; individual answers list only requests the viewer can open.
    var bind = new ArrayList<Object>(List.of(edition));
    var definition = Service.schema(db, "sc_request");
    String visible =
        FieldAccess.allowed(db, definition, "state")
            ? RecordAccess.filter(db, "s.request_id", bind)
            : "1=0";
    var feedback =
        page(
            db,
            "SELECT "
                + columns(db)
                + SURVEYS
                + " WHERE s.edition=? AND s.status='answered' AND "
                + visible
                + " ORDER BY s.decided DESC,s.survey_id",
            bind,
            offset(args));
    if (!FieldAccess.allowed(db, definition, "number"))
      objects(feedback.get("rows")).forEach(row -> row.put("request_number", ""));
    boolean administrator = administrator(db);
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
        "questions",
        summary(db, edition, objects(selected.get("questions"))),
        "email",
        email,
        "email_available",
        db.emailDelivery,
        "can_assign_managers",
        administrator,
        "groups",
        administrator ? RecordAccess.groups(db) : List.of(),
        "feedback",
        feedback);
  }

  /** Current email content for one invitation, or null when its recipient can no longer receive it. */
  private static Map<String, Object> content(Store.Db db, Map<String, Object> row)
      throws SQLException {
    var account =
        db.one(
            "SELECT email,role FROM os_user WHERE user_id=? AND active=1 AND"
                + " password_reset_required=0 AND notifications=1 AND email_verified=1 AND"
                + " api_only=0",
            row.get("recipient"));
    if (account == null) return null;
    String id = row.get("survey_id").toString(), viewer = db.viewerId, role = db.viewerRole;
    try {
      db.viewerId = row.get("recipient").toString();
      db.viewerRole = account.get("role").toString();
      var invitation = receipt(db, id);
      if (!"pending".equals(invitation.get("status"))) return null;
      return map(
          "type",
          "survey",
          "survey_id",
          id,
          "email",
          account.get("email"),
          "number",
          invitation.get("request_number"),
          "question",
          invitation.get("question"),
          "path",
          "/request-surveys/" + id);
    } catch (Failure hidden) {
      return null;
    } finally {
      db.viewerId = viewer;
      db.viewerRole = role;
    }
  }

  static void queue(Store store, Store.Db db, long now) throws Exception {
    // The outbox lock serializes overlapping workers, so the second sees the invitation already queued.
    if (db.postgres) db.all("SELECT pg_advisory_xact_lock(18439,6)");
    for (var row :
        db.all(
            "SELECT survey_id,recipient FROM os_request_survey WHERE email='pending' ORDER BY"
                + " issued,survey_id LIMIT 25")) {
      var payload = content(db, row);
      String job =
          payload == null
              ? ""
              : Outbox.enqueue(
                  db,
                  store.secret,
                  "email.survey",
                  row.get("survey_id").toString(),
                  payload,
                  now + Duration.ofDays(14).toMillis());
      db.update(
          "UPDATE os_request_survey SET email=?,job_id=? WHERE survey_id=?",
          job.isEmpty() ? "skipped" : "queued",
          job,
          row.get("survey_id"));
    }
  }

  /** Recheck immediately before transport; an answered, withdrawn or hidden invitation cancels the message. */
  static boolean valid(Store.Db db, Map<String, Object> payload) throws SQLException {
    var row =
        db.one(
            "SELECT survey_id,recipient FROM os_request_survey WHERE email='queued' AND survey_id=?",
            payload.get("survey_id"));
    return row != null && payload.equals(content(db, row));
  }

  static String subject(Map<String, Object> payload) {
    return "How was request " + payload.get("number") + "?";
  }

  static String text(String base, Map<String, Object> payload) {
    return "Your request "
        + payload.get("number")
        + " is complete. The service desk asks:\n\n"
        + payload.get("question")
        + "\n\nAnswer or decline the short survey:\n"
        + base
        + payload.get("path");
  }
}
