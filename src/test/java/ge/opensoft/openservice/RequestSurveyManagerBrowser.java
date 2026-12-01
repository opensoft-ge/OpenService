package ge.opensoft.openservice;

import static com.microsoft.playwright.assertions.PlaywrightAssertions.assertThat;
import static ge.opensoft.openservice.RequestSurveyBrowser.button;
import static ge.opensoft.openservice.RequestSurveyBrowser.link;
import static ge.opensoft.openservice.Values.*;

import com.microsoft.playwright.*;
import com.microsoft.playwright.options.SelectOption;
import java.util.*;

/** An administrator delegates the request survey, a manager adds questions and an employee answers them. */
final class RequestSurveyManagerBrowser {
  private static Locator label(Page page, String text) {
    return page.getByLabel(text, new Page.GetByLabelOptions().setExact(true));
  }

  private static String complete(BrowserTest h, String buyer) throws Exception {
    try (var db = h.store.open()) {
      PlatformFoundationTest.bind(db);
      ApprovalTest.as(db, buyer);
      var item = Requests.create(db, buyer, map("short_description", "Docking station"));
      ApprovalTest.as(db, "admin");
      for (var state : List.of("fulfilling", "complete"))
        Service.update(db, "sc_request", item, map("state", state), "admin", "admin", null);
      db.connection.commit();
      return item.get("sys_id").toString();
    }
  }

  /** Browser journeys share one database, so leave a plain administrator-run survey behind. */
  static void run(BrowserTest h) throws Exception {
    try {
      journey(h);
    } finally {
      try (var db = h.store.open()) {
        PlatformFoundationTest.bind(db);
        var policy = object(RequestSurveys.report(db, Map.of()).get("policy"));
        RequestSurveys.configure(
            db,
            map("edition", policy.get("edition"), "enabled", false, "question", policy.get("question"),
                "questions", List.of(), "probability", 100, "repeat_days", 0, "manager_group", ""));
        db.connection.commit();
      }
    }
  }

  private static void journey(BrowserTest h) throws Exception {
    String suffix = id().substring(0, 8), buyer = "Asked" + suffix, lead = "Lead" + suffix,
        team = "Survey quality " + suffix;
    try (var db = h.store.open()) {
      PlatformFoundationTest.bind(db);
      Service.createAccount(db, map("name", buyer, "password", WorkflowSupport.PASSWORD, "role", "requester"));
      Service.createAccount(db, map("name", lead, "password", WorkflowSupport.PASSWORD, "role", "agent"));
      String group = PlatformFoundationTest.record(db, "sys_user_group", team);
      db.update("INSERT INTO os_group_member(group_id,user_id) VALUES(?,?)", group, RecordAccess.owner(db, lead));
      db.connection.commit();
    }
    try (var driver = Playwright.create();
        var browser = driver.chromium().launch();
        var admin = browser.newContext();
        var manager = browser.newContext();
        var employee = browser.newContext()) {
      var staff = admin.newPage();
      h.login(staff, "admin");
      staff.navigate(h.base() + "/admin/request-surveys");
      label(staff, "Issue surveys for newly completed requests").selectOption("true");
      label(staff, "Survey managers").selectOption(new SelectOption().setLabel(team));
      button(staff, "Save survey settings").press("Enter");
      assertThat(label(staff, "Survey managers").locator("option:checked")).hasText(team);

      var desk = manager.newPage();
      FulfilmentBrowserAcceptance.login(h, desk, lead);
      desk.navigate(h.base() + "/requests");
      link(desk, "Request satisfaction report").press("Enter");
      assertThat(label(desk, "Survey managers")).hasCount(0);
      label(desk, "Further question 1").fill("Did the equipment arrive working?");
      label(desk, "Answer type for question 1").selectOption("yes_no");
      label(desk, "Require an answer to question 1").check();
      label(desk, "Sampling probability (percent)").fill("100");
      button(desk, "Save survey settings").press("Enter");
      label(desk, "Further question 2").fill("How clear were the delivery updates?");
      label(desk, "Answer type for question 2").selectOption("rating");
      button(desk, "Save survey settings").press("Enter");
      label(desk, "Further question 3").fill("What should we change?");
      label(desk, "Answer type for question 3").selectOption("text");
      button(desk, "Save survey settings").press("Enter");
      assertThat(label(desk, "Require an answer to question 1")).isChecked();
      assertThat(label(desk, "Require an answer to question 3")).not().isChecked();
      ReleaseBrowserAcceptance.checkAccessible(desk);

      complete(h, buyer);
      complete(h, buyer);
      var user = employee.newPage();
      FulfilmentBrowserAcceptance.login(h, user, buyer);
      user.navigate(h.base() + "/request-surveys");
      assertThat(user.locator("main li a")).hasCount(2);
      user.locator("main li a").first().press("Enter");
      label(user, "Satisfaction rating").selectOption("4");
      label(user, "Did the equipment arrive working?").selectOption("true");
      label(user, "How clear were the delivery updates? (optional)").selectOption("3");
      label(user, "What should we change? (optional)").fill("Call before arriving");
      button(user, "Submit feedback").press("Enter");
      assertThat(user.locator("main")).containsText("Feedback recorded · 4 out of 5");
      assertThat(user.locator("main dd")).hasText(new String[] {"Yes", "3", "Call before arriving"});
      user.navigate(h.base() + "/request-surveys");
      user.locator("main li a").first().press("Enter");
      label(user, "Satisfaction rating").selectOption("2");
      label(user, "Did the equipment arrive working?").selectOption("false");
      button(user, "Dark mode").click();
      user.setViewportSize(390, 844);
      ReleaseBrowserAcceptance.checkAccessible(user);
      button(user, "Submit feedback").press("Enter");
      assertThat(user.locator("main dd")).hasText(new String[] {"No", "Skipped", "Skipped"});

      desk.reload();
      assertThat(desk.locator("main")).containsText("Yes 1 · No 1");
      assertThat(desk.locator("main")).containsText("Mean 3.0 out of 5");
      assertThat(desk.locator("main")).containsText("Call before arriving");
      // Revoking the group membership closes the report on the next request.
      try (var db = h.store.open()) {
        db.update("DELETE FROM os_group_member WHERE user_id=?", RecordAccess.owner(db, lead));
        db.connection.commit();
      }
      desk.navigate(h.base() + "/requests");
      assertThat(link(desk, "Request satisfaction report")).hasCount(0);
      staff.navigate(h.base() + "/requests");
      assertThat(link(staff, "Request satisfaction report")).hasCount(1);
    }
  }
}
