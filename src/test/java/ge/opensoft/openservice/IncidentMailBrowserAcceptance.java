package ge.opensoft.openservice;

import static com.microsoft.playwright.assertions.PlaywrightAssertions.assertThat;
import static ge.opensoft.openservice.Values.*;

import com.microsoft.playwright.*;
import com.microsoft.playwright.options.AriaRole;
import java.nio.file.Path;

/** The employee turns incident email on and off from the report page, by keyboard, in both themes. */
final class IncidentMailBrowserAcceptance {
    private static Locator button(Page page, String name) {
        return page.getByRole(AriaRole.BUTTON, new Page.GetByRoleOptions().setName(name).setExact(true));
    }

    static void run(BrowserTest h) throws Exception {
        String reporter = "Mailer" + id().substring(0, 8), domain = reporter.toLowerCase() + ".test";
        try (var db = h.store.open()) {
            String admin = PlatformFoundationTest.bind(db);
            StarterDesk.install(db);
            Service.createAccount(db, map("name", reporter, "role", "requester", "password", WorkflowSupport.PASSWORD));
            db.update("UPDATE os_user SET email=? WHERE name=?", "person@" + domain, reporter);
            db.update("INSERT INTO os_inbound_mailbox(mailbox_id,address,sender_domain,gateway_id,active,revision) VALUES(?,?,?,?,1,1)",
                    id(), "help@" + domain, domain, admin);
            db.connection.commit();
        }
        try (var p = Playwright.create(); var browser = p.chromium().launch(); var context = browser.newContext()) {
            var page = context.newPage();
            FulfilmentBrowserAcceptance.login(h, page, reporter);
            page.navigate(h.base() + "/reported-incidents");
            assertThat(page.locator("main")).containsText("Email is off.");
            assertThat(page.locator("main")).containsText("Verify your email address");
            try (var db = h.store.open()) {
                db.update("UPDATE os_user SET email_verified=1 WHERE name=?", reporter);
                db.connection.commit();
            }
            page.reload();
            assertThat(page.getByText("Verify your email address")).hasCount(0);
            button(page, "Email me desk questions and resolutions").press("Enter");
            assertThat(button(page, "Turn off email updates")).isVisible();
            assertThat(page.locator("main")).containsText("reply with “Please reopen” in the subject");
            for (String theme : new String[] {"light", "dark"}) {
                if (theme.equals("dark")) {
                    page.getByRole(AriaRole.BUTTON, new Page.GetByRoleOptions().setName("Dark mode").setExact(true)).click();
                    page.setViewportSize(390, 844);
                }
                ReleaseBrowserAcceptance.accessible(page);
                page.screenshot(new Page.ScreenshotOptions().setPath(Path.of("target/incident-email-" + theme + ".png")).setFullPage(true));
            }
            button(page, "Turn off email updates").press("Enter");
            assertThat(page.locator("main")).containsText("Email is off.");
            try (var db = h.store.open()) {
                db.update("UPDATE os_inbound_mailbox SET active=0 WHERE sender_domain=?", domain);
                db.connection.commit();
            }
            page.reload();
            assertThat(page.locator("main")).containsText("has not configured a reply mailbox");
        }
    }
}
