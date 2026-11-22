package ge.opensoft.openservice;

import static com.microsoft.playwright.assertions.PlaywrightAssertions.assertThat;

import static ge.opensoft.openservice.Values.*;

import com.microsoft.playwright.*;
import com.microsoft.playwright.options.*;

import java.nio.file.Path;

final class CatalogueDraftBrowserAcceptance {
    private static void click(Page page, String button) {
        page.getByRole(AriaRole.BUTTON, new Page.GetByRoleOptions().setName(button).setExact(true))
                .click();
    }

    private static void link(Page page, String name) {
        page.getByRole(AriaRole.LINK, new Page.GetByRoleOptions().setName(name).setExact(true))
                .press("Enter");
    }

    static void run(BrowserTest h) throws Exception {
        String live;
        try (var db = h.store.open()) {
            var admin = ApprovalTest.as(db, "admin");
            for (String[] account :
                    new String[][] {
                        {"CatalogReleaseManager", "admin"}, {"CatalogReleaseEmployee", "requester"}
                    })
                Service.createAccount(
                        db,
                        map(
                                "name",
                                account[0],
                                "role",
                                account[1],
                                "password",
                                WorkflowSupport.PASSWORD));
            live =
                    Catalogue.save(
                                    db,
                                    admin.get("user_id").toString(),
                                    "",
                                    CatalogueAcceptance.offering("Employee stationery", 0, true))
                            .get("offering_id")
                            .toString();
            db.connection.commit();
        }
        try (var p = Playwright.create();
                var browser = p.chromium().launch();
                var owner = browser.newContext();
                var manager = browser.newContext();
                var employee = browser.newContext()) {
            Page author = owner.newPage(), review = manager.newPage(), buyer = employee.newPage();
            h.login(author, "admin");
            h.login(review, "CatalogReleaseManager");
            FulfilmentBrowserAcceptance.login(h, buyer, "CatalogReleaseEmployee");
            String adminUrl = h.base() + "/admin/catalogue/" + live;
            author.navigate(adminUrl);
            link(author, "Review and publish versions");
            String release = author.url();
            click(author, "Check out working copy");
            link(author, "Edit working copy");
            author.getByLabel("Offering name").fill("Stationery for remote offices");
            click(author, "Save offering");
            link(author, "Manage questions");
            author.getByLabel("Question key", new Page.GetByLabelOptions().setExact(true))
                    .fill("destination");
            author.getByLabel("Question label").fill("Delivery location");
            author.getByLabel("Answer required").selectOption("true");
            click(author, "Save question");
            link(author, "Back to offering");
            link(author, "Review and publish versions");
            author.getByLabel("Delivery location (required)").fill("North");
            click(author, "Validate example answers");
            assertThat(author.getByRole(AriaRole.STATUS)).containsText("Example answers accepted");
            buyer.navigate(h.base() + "/catalogue/" + live);
            assertThat(buyer.getByRole(AriaRole.HEADING, new Page.GetByRoleOptions().setLevel(1)))
                    .hasText("Employee stationery");
            click(buyer, "Submit service request");
            assertThat(buyer.locator("main")).containsText("Employee stationery");
            author.getByLabel("Reason").fill("Remote offices need a delivery location");
            click(author, "Submit for review");
            assertThat(
                            author.getByRole(
                                    AriaRole.BUTTON,
                                    new Page.GetByRoleOptions().setName("Approve and publish")))
                    .hasCount(0);
            review.navigate(release);
            assertThat(review.locator("main")).containsText("Awaiting independent review");
            ReleaseBrowserAcceptance.accessible(review);
            review.screenshot(
                    new Page.ScreenshotOptions()
                            .setPath(Path.of("target/catalogue-release-desktop.png"))
                            .setFullPage(true));
            review.setViewportSize(390, 844);
            click(review, "Dark mode");
            ReleaseBrowserAcceptance.checkAccessible(review);
            review.screenshot(
                    new Page.ScreenshotOptions()
                            .setPath(Path.of("target/catalogue-release-mobile-dark.png"))
                            .setFullPage(true));
            review.getByLabel("Reason").fill("Validated the new delivery form");
            click(review, "Approve and publish");
            assertThat(review.locator("main")).containsText("Validated the new delivery form");
            buyer.navigate(h.base() + "/catalogue/" + live);
            buyer.getByLabel("Delivery location (required)").fill("South warehouse");
            click(buyer, "Submit service request");
            assertThat(buyer.locator("main")).containsText("South warehouse");
        }
    }
}
