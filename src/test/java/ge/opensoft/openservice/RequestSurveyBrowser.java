package ge.opensoft.openservice;

import static com.microsoft.playwright.assertions.PlaywrightAssertions.assertThat;
import static ge.opensoft.openservice.Values.*;

import com.microsoft.playwright.*;
import com.microsoft.playwright.options.AriaRole;
import java.util.*;

final class RequestSurveyBrowser {
  static Locator link(Page page, String label) {
    return page.getByRole(AriaRole.LINK, new Page.GetByRoleOptions().setName(label).setExact(true));
  }

  static Locator button(Page page, String label) {
    return page.getByRole(
        AriaRole.BUTTON, new Page.GetByRoleOptions().setName(label).setExact(true));
  }

  static void run(BrowserTest h) throws Exception {
    String suffix = id().substring(0, 8), buyer = "Survey" + suffix, offering;
    try (var db = h.store.open()) {
      var actor = PlatformFoundationTest.bind(db);
      Service.createAccount(
          db, map("name", buyer, "password", WorkflowSupport.PASSWORD, "role", "requester"));
      String group = PlatformFoundationTest.record(db, "sys_user_group", "Survey desk " + suffix);
      offering =
          Catalogue.save(db, actor, "", CatalogueAcceptance.offering("Delivery " + suffix, 0, true))
              .get("offering_id")
              .toString();
      CatalogueRouting.save(db, actor, offering, map("revision", 1, "group_id", group));
      db.connection.commit();
    }
    try (var driver = Playwright.create();
        var browser = driver.chromium().launch();
        var admin = browser.newContext();
        var employee = browser.newContext()) {
      var staff = admin.newPage();
      h.login(staff, "admin");
      staff.navigate(h.base() + "/requests");
      link(staff, "Request satisfaction report").press("Enter");
      staff.getByLabel("Rating question").fill("How satisfied are you with delivery?");
      staff.getByLabel("Issue surveys for newly completed requests").selectOption("true");
      button(staff, "Save survey settings").press("Enter");
      ReleaseBrowserAcceptance.checkAccessible(staff);
      var user = employee.newPage();
      FulfilmentBrowserAcceptance.login(h, user, buyer);
      user.navigate(h.base() + "/catalogue/" + offering);
      user.getByLabel("Request details").fill("A delivery for my desk");
      button(user, "Submit service request").press("Enter");
      link(user, "Follow fulfilment").press("Enter");
      String receipt = user.url();
      staff.navigate(receipt);
      button(staff, "Claim fulfilment").press("Enter");
      staff.getByLabel("Shared outcome").fill("Delivery confirmed");
      button(staff, "Complete fulfilment").press("Enter");
      assertThat(link(staff, "View your satisfaction survey")).hasCount(0);
      user.reload();
      link(user, "View your satisfaction survey").press("Enter");
      String survey = user.url();
      ReleaseBrowserAcceptance.checkAccessible(user);
      user.screenshot(
          new Page.ScreenshotOptions()
              .setPath(java.nio.file.Path.of("target", "survey-desktop-light.png"))
              .setFullPage(true));
      user.navigate(h.base() + "/requests");
      link(user, "My request surveys · 1 awaiting a response").press("Enter");
      assertThat(user.locator("main li a")).hasCount(1);
      user.locator("main li a").press("Enter");
      assertThat(user).hasURL(survey);
      button(user, "Dark mode").click();
      user.setViewportSize(390, 844);
      ReleaseBrowserAcceptance.checkAccessible(user);
      user.screenshot(
          new Page.ScreenshotOptions()
              .setPath(java.nio.file.Path.of("target", "survey-mobile-dark.png"))
              .setFullPage(true));
      user.getByLabel("Satisfaction rating").selectOption("5");
      user.getByLabel("Comments (optional)")
          .fill("Delivered to reception <strong>thank you</strong>.");
      button(user, "Submit feedback").press("Enter");
      assertThat(user.locator("main")).containsText("Feedback recorded · 5 out of 5");
      assertThat(user.locator("main strong")).hasCount(0);
      user.navigate(h.base() + "/requests");
      assertThat(link(user, "My request surveys")).isVisible();
      staff.navigate(h.base() + "/admin/request-surveys");
      assertThat(staff.locator("main"))
          .containsText("Delivered to reception <strong>thank you</strong>.");
      assertThat(staff.locator("main")).containsText("100.0%");
      staff.getByLabel("Issue surveys for newly completed requests").selectOption("false");
      button(staff, "Save survey settings").press("Enter");
      link(staff, "Previous edition").press("Enter");
      assertThat(staff.locator("main")).containsText("5.0 out of 5");
    }
  }
}
