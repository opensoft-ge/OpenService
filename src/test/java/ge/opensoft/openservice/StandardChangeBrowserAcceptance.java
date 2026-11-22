package ge.opensoft.openservice;

import static com.microsoft.playwright.assertions.PlaywrightAssertions.assertThat;

import static ge.opensoft.openservice.Values.*;

import com.microsoft.playwright.*;
import com.microsoft.playwright.options.*;

import java.nio.file.Path;

final class StandardChangeBrowserAcceptance {
    static void run(BrowserTest h) throws Exception {
        String group;
        try (var db = h.store.open()) {
            PlatformFoundationTest.bind(db);
            Service.createAccount(
                    db,
                    map(
                            "name",
                            "CatalogPlanner",
                            "role",
                            "agent",
                            "password",
                            WorkflowSupport.PASSWORD));
            group = PlatformFoundationTest.record(db, "sys_user_group", "Standby maintenance");
            db.connection.commit();
        }
        try (var p = Playwright.create();
                var browser = p.chromium().launch();
                var staff = browser.newContext();
                var manager = browser.newContext()) {
            var desk = staff.newPage();
            h.login(desk, "CatalogPlanner");
            desk.navigate(h.base() + "/workspace/change_request");
            desk.getByRole(
                            AriaRole.LINK,
                            new Page.GetByRoleOptions().setName("Standard change catalog"))
                    .click();
            desk.getByLabel("Fulfillment team").fill(group);
            var spec = StandardChangeAcceptance.spec(group);
            for (String field :
                    new String[] {
                        "title", "implementation", "impact", "backout", "test", "tasks", "reason"
                    }) desk.locator("[name=" + field + "]").fill(spec.get(field).toString());
            MajorIncidentsBrowserAcceptance.click(desk, "Submit proposal");
            assertThat(desk.locator("main")).containsText("Proposal awaiting review");
            String url = desk.url();
            var review = manager.newPage();
            h.login(review, "admin");
            review.navigate(url);
            review.setViewportSize(1440, 960);
            ReleaseBrowserAcceptance.accessible(review);
            review.screenshot(
                    new Page.ScreenshotOptions()
                            .setPath(Path.of("target/standard-change-review.png"))
                            .setFullPage(true));
            review.getByLabel("Review decision reason")
                    .fill("Approved the verification and backout steps");
            MajorIncidentsBrowserAcceptance.click(review, "Approve proposal");
            desk.reload();
            desk.setViewportSize(390, 844);
            MajorIncidentsBrowserAcceptance.click(desk, "Dark mode");
            assertThat(desk.locator("main")).containsText("Published edition 1");
            ReleaseBrowserAcceptance.accessible(desk);
            desk.screenshot(
                    new Page.ScreenshotOptions()
                            .setPath(Path.of("target/standard-change-catalog-mobile.png"))
                            .setFullPage(true));
            MajorIncidentsBrowserAcceptance.click(desk, "Create change request");
            String plan = desk.url() + "/plan";
            desk.navigate(plan);
            assertThat(desk.locator("main")).containsText("Edition 1 approved by admin");
            desk.navigate(url);
            desk.getByText("Propose a revision", new Page.GetByTextOptions().setExact(true))
                    .click();
            assertThat(desk.locator("textarea[name=tasks]"))
                    .hasValue("Move standby\nVerify replication");
            desk.getByLabel("Reason for this proposal").fill("Improve verification");
            MajorIncidentsBrowserAcceptance.click(desk, "Submit revision");
            review.reload();
            review.getByLabel("Review decision reason").fill("Retain the existing edition");
            MajorIncidentsBrowserAcceptance.click(review, "Reject proposal");
            desk.reload();
            desk.getByText("Request retirement", new Page.GetByTextOptions().setExact(true))
                    .click();
            desk.getByLabel("Reason for retirement").fill("Equipment decommissioned");
            MajorIncidentsBrowserAcceptance.click(desk, "Submit retirement");
            review.reload();
            review.getByLabel("Review decision reason").fill("Confirmed replacement");
            MajorIncidentsBrowserAcceptance.click(review, "Approve proposal");
            assertThat(review.locator("main")).containsText("This procedure has been retired");
            desk.navigate(plan);
            assertThat(desk.locator("main")).containsText("Edition 1 approved by admin");
        }
    }
}
