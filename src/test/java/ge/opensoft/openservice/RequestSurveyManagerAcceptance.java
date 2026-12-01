package ge.opensoft.openservice;

import static ge.opensoft.openservice.Values.*;
import static ge.opensoft.openservice.WorkflowSupport.*;
import static org.junit.jupiter.api.Assertions.*;

import java.net.http.HttpResponse;
import java.util.*;
import java.util.concurrent.TimeUnit;
import org.apache.commons.codec.digest.DigestUtils;

/** Delegated survey managers, further questions, sampling and email invitations (OS-REQ-SURVEY-02). */
final class RequestSurveyManagerAcceptance {
  static final String STAFF = "admin",
      LEAD = "SurveyLead",
      OUTSIDER = "SurveyOutsider",
      OWNER = "SurveyEmployee",
      PEER = "SurveyColleague";
  static final String REPORT = "/api/openservice/request-survey-report",
      BOX = "/api/openservice/request-surveys",
      QUESTION = "How satisfied are you with delivery?";
  private final WorkflowSupport h;

  RequestSurveyManagerAcceptance(WorkflowSupport h) {
    this.h = h;
  }

  private static Map<String, Object> result(HttpResponse<byte[]> r, int code) {
    assertEquals(code, r.statusCode(), html(r));
    return code < 300 ? object(parsed(r).get("result")) : map();
  }

  private Map<String, Object> get(String path, String who) throws Exception {
    return result(h.get(path, auth(who)), 200);
  }

  private Map<String, Object> post(String path, Object payload, String who, int code)
      throws Exception {
    return result(h.json("POST", path, payload, auth(who)), code);
  }

  private void sql(String statement, Object... values) throws Exception {
    try (var db = h.store.open()) {
      db.update(statement, values);
      db.connection.commit();
    }
  }

  private Map<String, Object> row(String statement, Object... values) throws Exception {
    try (var db = h.store.open()) {
      return db.one(statement, values);
    }
  }

  /** A requester-owned request moved to complete, then the survey row (or null) it produced. */
  private String complete(String who) throws Exception {
    try (var db = h.store.open()) {
      ApprovalTest.as(db, who);
      var item = Requests.create(db, who, map("short_description", "Monitor delivery"));
      ApprovalTest.as(db, STAFF);
      for (var state : List.of("fulfilling", "complete"))
        Service.update(db, "sc_request", item, map("state", state), STAFF, "admin", null);
      db.connection.commit();
      return item.get("sys_id").toString();
    }
  }

  private void state(String request, String state) throws Exception {
    result(
        h.json("PATCH", "/api/now/table/sc_request/" + request, map("state", state), auth(STAFF)),
        200);
  }

  private String invitation(String request) throws Exception {
    var survey =
        row(
            "SELECT survey_id FROM os_request_survey WHERE request_id=? AND status<>'withdrawn'",
            request);
    return survey == null ? null : survey.get("survey_id").toString();
  }

  private Map<String, Object> settings(int edition, Object... extra) {
    var body = map("edition", edition, "enabled", true, "question", QUESTION);
    for (int i = 0; i < extra.length; i += 2) body.put((String) extra[i], extra[i + 1]);
    return body;
  }

  private int edition() throws Exception {
    return (Integer) object(get(REPORT, STAFF).get("policy")).get("edition");
  }

  private static Map<String, Object> question(String text, String type, boolean mandatory) {
    return map("text", text, "type", type, "mandatory", mandatory);
  }

  private String group(String name, String... members) throws Exception {
    try (var db = h.store.open()) {
      PlatformFoundationTest.bind(db);
      String group =
          Service.create(db, "sys_user_group", map("short_description", name), "admin")
              .get("sys_id")
              .toString();
      for (String member : members)
        db.update(
            "INSERT INTO os_group_member(group_id,user_id) VALUES(?,?)",
            group,
            RecordAccess.owner(db, member));
      db.connection.commit();
      return group;
    }
  }

  void managers() throws Exception {
    h.account(LEAD, "agent");
    h.account(OUTSIDER, "agent");
    h.account(OWNER, "requester");
    h.account(PEER, "requester");
    String team = group("Service quality", LEAD, OWNER), other = group("Facilities");
    // Before any group is assigned, only administrators run the survey.
    result(h.get(REPORT, auth(LEAD)), 403);
    assertFalse(html(h.get("/requests", auth(LEAD))).contains("Request satisfaction report"));
    post(REPORT, settings(0, "manager_group", "f".repeat(32)), STAFF, 400);
    post(REPORT, settings(0, "manager_group", 7), STAFF, 400);
    post(REPORT, settings(0, "manager_group", team), STAFF, 200);
    assertTrue(html(h.get("/requests", auth(LEAD))).contains("Request satisfaction report"));
    // A requester in the group is not staff and an agent outside it is not a manager.
    result(h.get(REPORT, auth(OWNER)), 403);
    result(h.get(REPORT, auth(OUTSIDER)), 403);
    post(REPORT, settings(1, "probability", 50), OUTSIDER, 403);
    var page = get(REPORT, LEAD);
    assertEquals(false, page.get("can_assign_managers"));
    assertEquals(List.of(), page.get("groups"));
    assertEquals(true, get(REPORT, STAFF).get("can_assign_managers"));
    assertEquals(2, objects(get(REPORT, STAFF).get("groups")).size());
    post(REPORT, settings(1, "manager_group", other), LEAD, 403);
    post(REPORT, settings(1, "manager_group", ""), LEAD, 403);
    // Validation of every new setting.
    for (var invalid :
        List.<Map<String, Object>>of(
            settings(1, "probability", 0),
            settings(1, "probability", 101),
            settings(1, "probability", "50"),
            settings(1, "repeat_days", -1),
            settings(1, "repeat_days", 366),
            settings(1, "email", "yes"),
            settings(1, "unknown", 1),
            settings(1, "questions", "one"),
            settings(1, "questions", Collections.nCopies(10, question("Q", "text", false))),
            settings(1, "questions", List.of("text")),
            settings(1, "questions", List.of(question("Q", "number", false))),
            settings(1, "questions", List.of(question("Q", null, false))),
            settings(1, "questions", List.of(map("text", "Q", "type", "text", "mandatory", "yes"))),
            settings(1, "questions", List.of(question(" ", "text", false))),
            settings(1, "questions", List.of(map("text", "Q", "type", "text"))),
            map("edition", 1, "enabled", true)))
      post(REPORT, invalid, LEAD, 400);
    // The settings form: a question row without a type is refused, not a server error.
    result(
        h.protectedForm(
            "/admin/request-surveys",
            map("edition", "1", "enabled", "true", "question", QUESTION, "probability", "100",
                "repeat_days", "0", "q_text_0", "Q"),
            auth(LEAD)),
        400);
    assertEquals(1, edition());
    var further =
        List.of(
            question("  Did the equipment arrive working?  ", "yes_no", true),
            question("How clear were the delivery updates?", "rating", false),
            question("What should we change?", "text", false));
    var saved = post(REPORT, settings(1, "questions", further), LEAD, 200);
    var policy = object(saved.get("policy"));
    assertEquals(2, policy.get("edition"));
    assertEquals("Did the equipment arrive working?", objects(policy.get("questions")).getFirst().get("text"));
    assertEquals(team, policy.get("manager_group"));
    // Omitted settings keep their values; an identical save creates no edition.
    assertEquals(2, object(post(REPORT, settings(2), LEAD, 200).get("policy")).get("edition"));
    assertEquals(3, objects(object(get(REPORT, LEAD).get("policy")).get("questions")).size());
    try (var db = h.store.open()) {
      var event =
          db.one(
              "SELECT actor_id FROM os_security_event WHERE action='request_survey.configured'"
                  + " ORDER BY sequence DESC LIMIT 1");
      assertEquals(RecordAccess.owner(db, LEAD), event.get("actor_id"));
    }

    String request = complete(OWNER), survey = BOX + "/" + invitation(request);
    var invite = get(survey, OWNER);
    assertEquals(3, objects(invite.get("questions")).size());
    assertEquals(List.of(), invite.get("answers"));
    var base = map("operation", "answer", "rating", 4);
    for (Object answers :
        List.of(
            List.of(true, 4),
            List.of(true, 4, "Fine", "extra"),
            "yes",
            Arrays.asList(null, 4, "Fine"),
            Arrays.asList("", null, null),
            Arrays.asList("yes", 4, "Fine"),
            Arrays.asList(true, 6, "Fine"),
            Arrays.asList(true, 0, "Fine"),
            Arrays.asList(true, "4", "Fine"),
            Arrays.asList(true, 4, 5),
            Arrays.asList(true, 4, "x".repeat(1001)),
            Arrays.asList(true, 4, "x\0y"))) {
      var body = new LinkedHashMap<>(base);
      body.put("answers", answers);
      post(survey, body, OWNER, 400);
    }
    // The employee form: a yes_no answer other than true, false or empty is refused.
    var maybe =
        h.protectedForm(
            "/request-surveys/" + invitation(request),
            map("operation", "answer", "rating", "4", "answer_0", "maybe", "answer_1", "",
                "answer_2", ""),
            auth(OWNER));
    assertEquals(400, maybe.statusCode(), html(maybe));
    assertEquals("pending", get(survey, OWNER).get("status"));
    // Leaving answers out works only when no further question is required.
    post(survey, base, OWNER, 400);
    var answer = new LinkedHashMap<String, Object>(base);
    answer.put("answers", Arrays.asList(true, null, "  Call before arriving  "));
    var answered = post(survey, answer, OWNER, 200);
    assertEquals(Arrays.asList(true, null, "Call before arriving"), answered.get("answers"));
    assertEquals(answered, post(survey, answer, OWNER, 200));
    var different = new LinkedHashMap<String, Object>(answer);
    different.put("answers", Arrays.asList(false, null, "Call before arriving"));
    post(survey, different, OWNER, 409);

    String second = BOX + "/" + invitation(complete(PEER));
    var blank = new LinkedHashMap<String, Object>(base);
    blank.put("answers", Arrays.asList(false, null, ""));
    assertEquals(Arrays.asList(false, null, null), post(second, blank, PEER, 200).get("answers"));
    String third = BOX + "/" + invitation(complete(PEER));
    var rated = new LinkedHashMap<String, Object>(base);
    rated.put("answers", Arrays.asList(true, 2, null));
    post(third, rated, PEER, 200);

    var report = get(REPORT + "?edition=2", LEAD);
    var summary = objects(report.get("questions"));
    assertEquals(List.of(3L, 1L, 1L).toString(),
        summary.stream().map(q -> q.get("answered")).toList().toString());
    assertEquals(List.of(2, 1), List.of(summary.get(0).get("yes"), summary.get(0).get("no")));
    assertEquals(2.0, summary.get(1).get("mean"));
    assertEquals(1, object(summary.get(1).get("ratings")).get("2"));
    assertFalse(summary.get(2).containsKey("mean"));
    assertEquals(map("none", 3), report.get("email"));
    assertEquals(3, objects(object(report.get("feedback")).get("rows")).size());
    // The manager's answer list follows record access; the totals still cover the edition.
    try (var db = h.store.open()) {
      String admin = PlatformFoundationTest.bind(db);
      RecordAccess.change(
          db,
          Service.record(db, "sc_request", request),
          admin,
          map("visibility", "private", "owner_id", admin));
      db.connection.commit();
    }
    report = get(REPORT + "?edition=2", LEAD);
    assertEquals(3L, ((Number) object(report.get("counts")).get("answered")).longValue());
    var rows = objects(object(report.get("feedback")).get("rows"));
    assertEquals(2, rows.size());
    assertFalse(rows.toString().contains("Call before arriving"));
    assertEquals(3, objects(object(get(REPORT + "?edition=2", STAFF).get("feedback")).get("rows")).size());
    fieldRules();
    String browser = html(h.get("/admin/request-surveys?edition=2", auth(LEAD)));
    assertTrue(browser.contains("Yes 2 · No 1"), browser);
    assertTrue(browser.contains("Mean 2.0 out of 5"), browser);
    assertTrue(browser.contains("Not emailed · 3"), browser);
    assertFalse(browser.contains("Survey managers</label>"), browser);
    assertTrue(html(h.get("/admin/request-surveys", auth(STAFF))).contains("Survey managers</label>"));
    // A new edition starts its per-question totals from zero.
    post(REPORT, settings(2, "probability", 90), LEAD, 200);
    assertNull(objects(get(REPORT, LEAD).get("questions")).get(1).get("mean"));
    // A deleted manager group leaves administrators in charge, and saves that omit it still work.
    String retired = group("Retired quality team");
    post(REPORT, settings(3, "manager_group", retired), STAFF, 200);
    sql("DELETE FROM os_record WHERE sys_id=?", retired);
    assertEquals(5, object(post(REPORT, settings(4, "probability", 80), STAFF, 200).get("policy")).get("edition"));
    post(REPORT, settings(5, "manager_group", team), STAFF, 200);
    // Removing the lead from the group ends their access immediately.
    sql("DELETE FROM os_group_member WHERE group_id=? AND user_id=(SELECT user_id FROM os_user WHERE name=?)", team, LEAD);
    result(h.get(REPORT, auth(LEAD)), 403);
    post(REPORT, settings(6, "probability", 40), LEAD, 403);
    assertFalse(html(h.get("/requests", auth(LEAD))).contains("Request satisfaction report"));
  }

  /** The manager's answer list follows sc_request field read rules; totals and administrators do not change. */
  private void fieldRules() throws Exception {
    Map<String, Object> definition;
    try (var db = h.store.open()) {
      PlatformFoundationTest.bind(db);
      definition = Service.schema(db, "sc_request");
    }
    String previous = JSON.writeValueAsString(definition);
    var lead = get(REPORT + "?edition=2", LEAD);
    var staff = get(REPORT + "?edition=2", STAFF);
    var rows = objects(object(lead.get("feedback")).get("rows"));
    assertFalse(rows.isEmpty());
    rows.forEach(r -> assertFalse(r.get("request_number").toString().isEmpty(), r.toString()));
    try {
      for (String hidden : List.of("number", "state")) {
        Map<String, Object> restricted;
        try (var db = h.store.open()) {
          restricted = Service.schema(db, "sc_request");
        }
        restricted.putIfAbsent("version", 0);
        restricted.put(
            "field_rules", map(hidden, map("type", "string", "read_roles", List.of("admin"))));
        // number is a reserved identifier the configuration import refuses, so its rule is stored directly.
        if (hidden.equals("number")) ReferencePickerAcceptance.writeSchema(h, "sc_request", restricted);
        else FulfilmentBoundariesAcceptance.install(h, restricted);
        var report = get(REPORT + "?edition=2", LEAD);
        for (String total : List.of("counts", "eligible", "ratings", "mean", "questions", "email"))
          assertEquals(lead.get(total), report.get(total), hidden + " " + total);
        var shown = objects(object(report.get("feedback")).get("rows"));
        if (hidden.equals("number")) {
          var expected = new ArrayList<Map<String, Object>>();
          for (var r : rows) {
            var copy = new LinkedHashMap<>(r);
            copy.put("request_number", "");
            expected.add(copy);
          }
          assertEquals(expected, shown, "a hidden request number is blanked in the answer list");
        } else assertEquals(List.of(), shown, "an unreadable request state hides the answer list");
        assertEquals(staff, get(REPORT + "?edition=2", STAFF), hidden);
      }
    } finally {
      sql("UPDATE os_schema SET definition=" + dbJson() + " WHERE name='sc_request'", previous);
    }
  }

  private String dbJson() throws Exception {
    try (var db = h.store.open()) {
      return db.jsonParameter();
    }
  }

  /** Whether the survey engine draws this request into the edition's sample. */
  private static boolean drawn(String request, int edition, int probability) {
    return Long.parseLong(DigestUtils.sha256Hex(request + ":" + edition).substring(0, 8), 16) % 100
        < probability;
  }

  void sampling() throws Exception {
    Map<String, Object> definition;
    try (var db = h.store.open()) {
      PlatformFoundationTest.bind(db);
      definition = Service.schema(db, "sc_request");
    }
    String previous = JSON.writeValueAsString(definition);
    try {
      // Let staff reopen a completed request, as a permitted workflow can.
      definition.putIfAbsent("version", 0);
      object(definition.get("flow")).put("complete", List.of("fulfilling"));
      FulfilmentBoundariesAcceptance.install(h, definition);
      sample();
    } finally {
      try (var db = h.store.open()) {
        db.update(
            "UPDATE os_schema SET definition=" + db.jsonParameter() + " WHERE name='sc_request'",
            previous);
        db.connection.commit();
      }
    }
  }

  private void sample() throws Exception {
    h.account(OWNER, "requester");
    h.account(PEER, "requester");
    post(REPORT, settings(0, "probability", 30), STAFF, 200);
    int edition = edition();
    var sampled = new ArrayList<String>();
    var skipped = new ArrayList<String>();
    for (int i = 0; i < 40 && (sampled.isEmpty() || skipped.isEmpty() || i < 12); i++) {
      String request = complete(i % 2 == 0 ? OWNER : PEER);
      (drawn(request, edition, 30) ? sampled : skipped).add(request);
      assertEquals(drawn(request, edition, 30), invitation(request) != null, request);
    }
    assertFalse(sampled.isEmpty());
    assertFalse(skipped.isEmpty());
    // Completing a skipped request again draws the same result.
    String retry = skipped.getFirst();
    state(retry, "fulfilling");
    state(retry, "complete");
    assertNull(invitation(retry));
    var report = get(REPORT, STAFF);
    assertEquals((long) sampled.size(), ((Number) report.get("eligible")).longValue());
    assertTrue(html(h.get("/admin/request-surveys", auth(STAFF))).contains("Sampling 30% · Repeat interval 0 days"));

    // Repeat interval: one invitation per employee per 30 days; withdrawn invitations do not count.
    post(REPORT, settings(edition, "probability", 100, "repeat_days", 30), STAFF, 200);
    sql("DELETE FROM os_request_survey");
    String first = complete(OWNER);
    assertNotNull(invitation(first));
    assertNull(invitation(complete(OWNER)));
    assertNotNull(invitation(complete(PEER)));
    sql("UPDATE os_request_survey SET issued='2000-01-01 00:00:00' WHERE request_id=?", first);
    String later = complete(OWNER);
    assertNotNull(invitation(later));
    state(later, "fulfilling");
    assertNull(invitation(later));
    String again = complete(OWNER);
    assertNotNull(invitation(again));
    var policy = object(get(REPORT, STAFF).get("policy"));
    assertEquals(List.of(100, 30), List.of(policy.get("probability"), policy.get("repeat_days")));
  }

  private List<String> deliver(MailSink sink, long now) throws Exception {
    var worker =
        new DeliveryWorker(new Store(h.environment), new SmtpDelivery(OutboxTest.mail(sink)));
    while (worker.runOne(now)) {}
    var messages = new ArrayList<String>();
    String message;
    while ((message = sink.messages.poll(messages.isEmpty() ? 2 : 0, TimeUnit.SECONDS)) != null)
      messages.add(message);
    return messages;
  }

  void email() throws Exception {
    h.account(OWNER, "requester");
    h.account(PEER, "requester");
    CustomerRepliesAcceptance.reset(h.environment);
    post(REPORT, settings(0, "email", true), STAFF, 409);
    assertFalse(html(h.get("/admin/request-surveys", auth(STAFF))).contains("Email invitations to verified addresses"));
    CustomerRepliesAcceptance.enable(h.environment, true);
    try {
      post(REPORT, settings(0, "email", true), STAFF, 200);
      // Saving again while email is already on needs no new check, through the API or the form.
      assertEquals(1, object(post(REPORT, settings(1), STAFF, 200).get("policy")).get("edition"));
      var form =
          map("edition", "1", "enabled", "true", "question", QUESTION, "probability", "100",
              "repeat_days", "0", "email", "true");
      assertEquals(302, h.protectedForm("/admin/request-surveys", form, auth(STAFF)).statusCode());
      assertEquals(1, edition());
      // Leaving email out of the form keeps it on; any value other than true or false is refused.
      form.remove("email");
      assertEquals(302, h.protectedForm("/admin/request-surveys", form, auth(STAFF)).statusCode());
      assertEquals(1, object(get(REPORT, STAFF).get("policy")).get("email"));
      form.put("email", "yes");
      var vague = h.protectedForm("/admin/request-surveys", form, auth(STAFF));
      assertEquals(400, vague.statusCode(), html(vague));
      assertEquals(1, edition());
      assertEquals(1, object(get(REPORT, STAFF).get("policy")).get("email"));
      sql("UPDATE os_user SET email='employee@desk.test',email_verified=1 WHERE name=?", OWNER);
      String request = complete(OWNER), survey = invitation(request);
      String unverified = invitation(complete(PEER));
      assertEquals("pending", row("SELECT email FROM os_request_survey WHERE survey_id=?", survey).get("email"));
      // The first transport attempt fails; the retry carries the same invitation and link.
      var attempts = new ArrayList<Map<String, Object>>();
      var failing =
          new DeliveryWorker(
              new Store(h.environment),
              (job, payload) -> {
                attempts.add(payload);
                throw new IllegalStateException("SMTP unavailable");
              });
      long now = System.currentTimeMillis() + 100;
      while (failing.runOne(now)) {}
      assertEquals(1, attempts.size());
      assertEquals("/request-surveys/" + survey, attempts.getFirst().get("path"));
      assertEquals("skipped", row("SELECT email FROM os_request_survey WHERE survey_id=?", unverified).get("email"));
      var job = row("SELECT o.state,o.error FROM os_request_survey s JOIN os_outbox o ON o.job_id=s.job_id WHERE s.survey_id=?", survey);
      assertEquals(List.of("queued", "DELIVERY_FAILED"), List.of(job.get("state"), job.get("error")));
      assertEquals(map("queued", 1, "skipped", 1), get(REPORT, STAFF).get("email"));
      assertEquals("pending", get(BOX + "/" + survey, OWNER).get("status"));
      try (var sink = new MailSink()) {
        var messages = deliver(sink, now + 600_000);
        assertEquals(1, messages.size());
        String message = messages.getFirst();
        String number = get("/api/now/table/sc_request/" + request, OWNER).get("number").toString();
        assertTrue(message.contains("To: employee@desk.test"), message);
        assertTrue(message.contains("Subject: How was request " + number + "?"), message);
        assertTrue(message.contains(QUESTION), message);
        assertTrue(message.contains("https://example.invalid/request-surveys/" + survey), message);
      }
      assertEquals(map("delivered", 1, "skipped", 1), get(REPORT, STAFF).get("email"));
      assertEquals("answered", post(BOX + "/" + survey, map("operation", "answer", "rating", 5), OWNER, 200).get("status"));

      // An invitation answered before transport is cancelled at the recheck.
      String early = invitation(complete(OWNER));
      new DeliveryWorker(new Store(h.environment), (job2, payload) -> fail("queue only"))
          .runOne(System.currentTimeMillis() - 60_000);
      post(BOX + "/" + early, map("operation", "decline"), OWNER, 200);
      try (var sink = new MailSink()) {
        assertTrue(deliver(sink, System.currentTimeMillis() + 600_000).isEmpty());
      }
      assertEquals("LINK_UNAVAILABLE", row("SELECT o.error FROM os_request_survey s JOIN os_outbox o ON o.job_id=s.job_id WHERE s.survey_id=?", early).get("error"));
      assertEquals(map("cancelled", 1, "delivered", 1, "skipped", 1), get(REPORT, STAFF).get("email"));
      // Outbox retention keeps the invitation's email history readable.
      sql("DELETE FROM os_outbox WHERE job_id=(SELECT job_id FROM os_request_survey WHERE survey_id=?)", survey);
      assertEquals(map("cancelled", 1, "retained", 1, "skipped", 1), get(REPORT, STAFF).get("email"));
      // A request removed before transport cancels its queued email.
      String removed = complete(OWNER);
      new DeliveryWorker(new Store(h.environment), (job3, payload) -> fail("queue only"))
          .runOne(System.currentTimeMillis() - 60_000);
      assertEquals(204, h.json("DELETE", "/api/now/table/sc_request/" + removed, map(), auth(STAFF)).statusCode());
      try (var sink = new MailSink()) {
        assertTrue(deliver(sink, System.currentTimeMillis() + 600_000).isEmpty());
      }
      try (var db = h.store.open()) {
        assertEquals(2, db.count("SELECT COUNT(*) FROM os_outbox WHERE kind='email.survey' AND error='LINK_UNAVAILABLE'"));
      }
      // A request the employee can no longer open is not emailed.
      String hidden = complete(OWNER);
      try (var db = h.store.open()) {
        String admin = PlatformFoundationTest.bind(db);
        RecordAccess.change(db, Service.record(db, "sc_request", hidden), admin,
            map("visibility", "private", "owner_id", admin));
        db.connection.commit();
      }
      new DeliveryWorker(new Store(h.environment), (job4, payload) -> fail("queue only"))
          .runOne(System.currentTimeMillis() - 60_000);
      assertEquals("skipped", row("SELECT email FROM os_request_survey WHERE request_id=?", hidden).get("email"));
      // Turning email off issues later invitations without email.
      post(REPORT, settings(edition(), "email", false), STAFF, 200);
      assertEquals("none", row("SELECT email FROM os_request_survey WHERE survey_id=?", invitation(complete(OWNER))).get("email"));
    } finally {
      CustomerRepliesAcceptance.reset(h.environment);
    }
    // With delivery disabled, email cannot be turned back on.
    post(REPORT, settings(edition(), "email", true), STAFF, 409);
  }
}
