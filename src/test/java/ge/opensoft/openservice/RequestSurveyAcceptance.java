package ge.opensoft.openservice;

import static ge.opensoft.openservice.Values.*;
import static ge.opensoft.openservice.WorkflowSupport.*;
import static org.junit.jupiter.api.Assertions.*;

import java.net.http.HttpResponse;
import java.util.*;
import java.util.concurrent.*;

final class RequestSurveyAcceptance {
  static final String STAFF = "admin", OWNER = "SurveyOwner", PEER = "SurveyPeer";
  static final String REPORT = "/api/openservice/request-survey-report",
      BOX = "/api/openservice/request-surveys";
  static final String QUESTION = "How satisfied are you with delivery?",
      SECOND = "How satisfied are you with the service desk?";
  private final WorkflowSupport h;

  RequestSurveyAcceptance(WorkflowSupport h) {
    this.h = h;
  }

  private Map<String, Object> get(String path, String who) throws Exception {
    return result(h.get(path, auth(who)), 200);
  }

  private static Map<String, Object> result(HttpResponse<byte[]> r, int code) {
    assertEquals(code, r.statusCode(), html(r));
    return code < 300 ? object(parsed(r).get("result")) : map();
  }

  private Map<String, Object> post(String path, Object payload, String who, int code)
      throws Exception {
    return result(h.json("POST", path, payload, auth(who)), code);
  }

  private void state(String request, String state) throws Exception {
    result(
        h.json("PATCH", "/api/now/table/sc_request/" + request, map("state", state), auth(STAFF)),
        200);
  }

  private String complete(String who) throws Exception {
    var item =
        post(
            "/api/openservice/requests",
            map("short_description", "Equipment request", "description", "Desk delivery"),
            who,
            201);
    String id = item.get("sys_id").toString();
    state(id, "fulfilling");
    state(id, "complete");
    return id;
  }

  private String invitation(String request, String who) throws Exception {
    return objects(get(BOX, who).get("rows")).stream()
        .filter(r -> request.equals(r.get("request_id")) && !"withdrawn".equals(r.get("status")))
        .findFirst()
        .orElseThrow()
        .get("survey_id")
        .toString();
  }

  private void visibility(String request, boolean restrict) throws Exception {
    try (var db = h.store.open()) {
      String admin = PlatformFoundationTest.bind(db);
      RecordAccess.change(
          db,
          Service.record(db, "sc_request", request),
          admin,
          map("visibility", restrict ? "private" : "workspace", "owner_id", restrict ? admin : ""));
      db.connection.commit();
    }
  }

  private void pagination() throws Exception {
    h.account("SurveyBatch", "requester");
    try (var db = h.store.open()) {
      for (int i = 0; i < 26; i++) {
        ApprovalTest.as(db, "SurveyBatch");
        var item = Requests.create(db, "SurveyBatch", map("short_description", "Batch " + i));
        ApprovalTest.as(db, STAFF);
        for (var state : List.of("fulfilling", "complete"))
          Service.update(db, "sc_request", item, map("state", state), STAFF, "admin", null);
        ApprovalTest.as(db, "SurveyBatch");
        var invite = RequestSurveys.forRequest(db, item.get("sys_id").toString());
        RequestSurveys.respond(
            db, invite.get("survey_id").toString(), map("operation", "answer", "rating", 5));
      }
      db.connection.commit();
    }
    for (var path : List.of(BOX, REPORT + "?edition=2")) {
      boolean personal = path.equals(BOX);
      var one = get(path, personal ? "SurveyBatch" : STAFF);
      var two = get(path + (personal ? "?" : "&") + "offset=25", personal ? "SurveyBatch" : STAFF);
      if (!personal) {
        one = object(one.get("feedback"));
        two = object(two.get("feedback"));
      }
      assertEquals(true, one.get("more"));
      assertEquals(false, two.get("more"));
      var seen = new HashSet<Object>();
      for (var page : List.of(one, two))
        for (var row : objects(page.get("rows"))) assertTrue(seen.add(row.get("survey_id")));
      assertEquals(26, seen.size());
    }
  }

  void deletion() throws Exception {
    h.account(OWNER, "requester");
    post(REPORT, map("edition", 0, "enabled", true, "question", QUESTION), STAFF, 200);
    String request = complete(OWNER);
    post(
        BOX + "/" + invitation(request, OWNER),
        map("operation", "answer", "rating", 4, "comments", "Removed later"),
        OWNER,
        200);
    assertEquals(1, get(REPORT + "?edition=1", STAFF).get("eligible"));
    var removed = h.json("DELETE", "/api/now/table/sc_request/" + request, map(), auth(STAFF));
    assertEquals(204, removed.statusCode(), html(removed));
    try (var db = h.store.open()) {
      assertEquals(
          0, db.count("SELECT COUNT(*) FROM os_request_survey WHERE request_id=?", request));
    }
    var report = get(REPORT + "?edition=1", STAFF);
    assertEquals(0, object(report.get("counts")).get("answered"));
    assertEquals(0, report.get("eligible"));
    assertNull(report.get("mean"));
    assertEquals(map("1", 0, "2", 0, "3", 0, "4", 0, "5", 0), report.get("ratings"));
    assertTrue(objects(object(report.get("feedback")).get("rows")).isEmpty());
  }

  void run() throws Exception {
    h.account(OWNER, "requester");
    h.account(PEER, "requester");
    complete(OWNER);
    assertTrue(objects(get(BOX, OWNER).get("rows")).isEmpty());
    assertNull(get(REPORT, STAFF).get("mean"));
    assertNull(get(REPORT, STAFF).get("response_percent"));
    result(h.get(REPORT, auth(OWNER)), 403);
    result(h.get(REPORT + "?extra=1", auth(STAFF)), 400);
    result(h.get(BOX + "?extra=1", auth(OWNER)), 400);
    result(h.get(BOX + "?offset=-1", auth(OWNER)), 400);
    var enable = map("edition", 0, "enabled", true, "question", QUESTION);
    post(REPORT, map(), STAFF, 400);
    post(REPORT, map("edition", 0, "enabled", "yes", "question", QUESTION), STAFF, 400);
    post(REPORT, enable, STAFF, 200);
    post(REPORT, enable, STAFF, 409);
    var unchanged = map("edition", 1, "enabled", true, "question", QUESTION);
    assertEquals(1, object(post(REPORT, unchanged, STAFF, 200).get("policy")).get("edition"));
    String a = complete(OWNER), b = complete(OWNER), d = complete(PEER);
    String first = BOX + "/" + invitation(a, OWNER),
        second = BOX + "/" + invitation(b, OWNER),
        declined = BOX + "/" + invitation(d, PEER);
    var answer = map("operation", "answer", "rating", 4, "comments", "  Delivered on time  ");
    assertEquals(3, get(REPORT, STAFF).get("eligible"));
    assertEquals(0.0, get(REPORT, STAFF).get("response_percent"));
    result(h.get(first, auth(PEER)), 404);
    post(first, answer, PEER, 404);
    result(h.get(first, auth(STAFF)), 404);
    post(first, map("operation", "later"), OWNER, 400);
    post(first, map("operation", "decline", "rating", 5), OWNER, 400);
    for (Object invalid : List.of(0, 6, "5", 1.5))
      post(first, map("operation", "answer", "rating", invalid, "comments", ""), OWNER, 400);
    for (Object invalid : List.of(10, "x".repeat(1001), "x\0y"))
      post(first, map("operation", "answer", "rating", 5, "comments", invalid), OWNER, 400);
    post(REPORT, map("edition", 1, "enabled", true, "question", SECOND), STAFF, 200);
    assertEquals(QUESTION, get(first, OWNER).get("question"));
    assertEquals(
        get("/api/now/table/sc_request/" + a, OWNER).get("number"),
        get(first, OWNER).get("request_number"));
    try (var pool = Executors.newFixedThreadPool(2)) {
      var jobs =
          List.<Callable<Integer>>of(
              () -> h.json("POST", first, answer, auth(OWNER)).statusCode(),
              () -> h.json("POST", first, answer, auth(OWNER)).statusCode());
      for (var response : pool.invokeAll(jobs)) assertEquals(200, response.get());
    }
    assertEquals("Delivered on time", get(first, OWNER).get("comments"));
    post(
        first,
        map("operation", "answer", "rating", 5, "comments", "Delivered on time"),
        OWNER,
        409);
    post(first, map("operation", "answer", "rating", 4, "comments", "Different"), OWNER, 409);
    post(first, map("operation", "decline"), OWNER, 409);
    assertEquals(
        302,
        h.protectedForm(
                declined.replace("/api/openservice", ""), map("operation", "decline"), auth(PEER))
            .statusCode());
    post(declined, map("operation", "decline"), PEER, 200);
    assertFalse(get(BOX, PEER).toString().contains("Delivered on time"));
    var report = get(REPORT + "?edition=1", STAFF);
    assertEquals(33.3, report.get("response_percent"));
    assertEquals(4.0, report.get("mean"));
    assertEquals(1, object(report.get("ratings")).get("4"));
    visibility(b, true);
    result(h.get(second, auth(OWNER)), 404);
    post(second, answer, OWNER, 404);
    assertEquals(1, objects(get(BOX, OWNER).get("rows")).size());
    visibility(b, false);
    Map<String, Object> definition;
    try (var db = h.store.open()) {
      PlatformFoundationTest.bind(db);
      definition = Service.schema(db, "sc_request");
    }
    String again;
    String previousSchema = JSON.writeValueAsString(definition);
    try {
      definition.putIfAbsent("version", 0);
      object(definition.get("flow")).put("complete", List.of("fulfilling"));
      FulfilmentBoundariesAcceptance.install(h, definition);
      Map<String, Object> restricted;
      try (var db = h.store.open()) {
        restricted = Service.schema(db, "sc_request");
      }
      restricted.put(
          "field_rules", map("state", map("type", "string", "read_roles", List.of("admin"))));
      FulfilmentBoundariesAcceptance.install(h, restricted);
      assertTrue(objects(get(BOX, OWNER).get("rows")).isEmpty());
      result(h.get(second, auth(OWNER)), 404);
      post(second, answer, OWNER, 404);
      assertFalse(html(h.get("/requests", auth(OWNER))).contains("awaiting a response"));
      try (var db = h.store.open()) {
        restricted = Service.schema(db, "sc_request");
      }
      restricted.remove("field_rules");
      FulfilmentBoundariesAcceptance.install(h, restricted);
      state(b, "fulfilling");
      post(second, answer, OWNER, 409);
      assertEquals("withdrawn", get(second, OWNER).get("status"));
      state(b, "complete");
      again = BOX + "/" + invitation(b, OWNER);
      assertNotEquals(second, again);
      assertEquals(SECOND, get(again, OWNER).get("question"));
      state(a, "fulfilling");
      state(a, "complete");
      assertEquals(first, BOX + "/" + invitation(a, OWNER));
    } finally {
      try (var db = h.store.open()) {
        db.update(
            "UPDATE os_schema SET definition=" + db.jsonParameter() + " WHERE name='sc_request'",
            previousSchema);
        db.connection.commit();
      }
    }
    pagination();
    post(REPORT, map("edition", 2, "enabled", false, "question", SECOND), STAFF, 200);
    complete(PEER);
    assertEquals(1, objects(get(BOX, PEER).get("rows")).size());
    assertEquals("answered", post(again, answer, OWNER, 200).get("status"));
    report = get(REPORT + "?edition=1", STAFF);
    assertEquals(50.0, report.get("response_percent"));
    assertEquals(1, object(report.get("counts")).get("withdrawn"));
    assertEquals(3, object(get(REPORT, STAFF).get("policy")).get("edition"));
    try (var db = h.store.open()) {
      assertEquals(
          28,
          db.count(
              "SELECT COUNT(*) FROM os_security_event WHERE action='request_survey.answered'"));
      assertEquals(
          1,
          db.count(
              "SELECT COUNT(*) FROM os_security_event WHERE action='request_survey.declined'"));
    }
  }
}
