package ge.opensoft.openservice;

import static com.microsoft.playwright.assertions.PlaywrightAssertions.assertThat;
import static ge.opensoft.openservice.Values.*;

import com.microsoft.playwright.*;
import com.microsoft.playwright.options.AriaRole;
import java.nio.file.Path;

/** The commander schedules an emailed briefing, sees each recipient's email state and resends a failure, by keyboard. */
final class BriefingMailBrowserAcceptance {
    static void run(BrowserTest h) throws Exception {
        String suffix = id().substring(0, 8), commander = "Commander" + suffix, recipient = "Stakeholder" + suffix, incident;
        try (var db = h.store.open()) {
            PlatformFoundationTest.bind(db);
            for (String name : new String[] {commander, recipient})
                Service.createAccount(db, map("name", name, "role", "agent", "password", WorkflowSupport.PASSWORD));
            db.update("UPDATE os_user SET email=?,email_verified=1 WHERE name=?", recipient.toLowerCase() + "@desk.test", recipient);
            incident = PlatformFoundationTest.record(db, "incident", "Checkout outage");
            MajorIncidents.command(db, incident, map("operation", "propose", "revision", 0, "record_revision", 0, "reason", "Checkout failing", "impact", "Orders blocked"));
            MajorIncidents.command(db, incident, map("operation", "accept", "revision", 1, "record_revision", 1, "reason", "Confirmed", "impact", "Orders blocked", "commander", commander));
            db.connection.commit();
        }
        try (var p = Playwright.create(); var browser = p.chromium().launch(); var context = browser.newContext()) {
            var page = context.newPage();
            FulfilmentBrowserAcceptance.login(h, page, commander);
            page.navigate(h.base() + "/record/incident/" + incident + "/major");
            var panel = page.locator("#briefings");
            page.getByLabel("Briefing title").fill("Executive update");
            page.getByLabel("Recipient usernames, separated by commas").fill(recipient);
            page.getByLabel("Also email each update to recipients with a verified address").press("Space");
            page.getByRole(AriaRole.BUTTON, new Page.GetByRoleOptions().setName("Schedule briefing")).press("Enter");
            assertThat(panel).containsText("Inbox and email");
            page.getByLabel("Message for recipients").fill("Failover in progress");
            page.getByRole(AriaRole.BUTTON, new Page.GetByRoleOptions().setName("Send briefing")).press("Enter");
            assertThat(panel).containsText(recipient + " · delivered · Email waiting for the delivery worker");
            try (var db = h.store.open()) {
                MajorBriefings.queue(h.store, db, System.currentTimeMillis());
                // Stand-in for a mail server that refused every attempt.
                db.update("UPDATE os_outbox SET state='failed',error='DELIVERY_FAILED' WHERE kind='email.briefing'");
                db.connection.commit();
            }
            page.reload();
            assertThat(panel).containsText(recipient + " · delivered · Email failed");
            var again = page.getByRole(AriaRole.BUTTON, new Page.GetByRoleOptions().setName("Email again to " + recipient));
            for (String theme : new String[] {"light", "dark"}) {
                if (theme.equals("dark")) {
                    page.getByRole(AriaRole.BUTTON, new Page.GetByRoleOptions().setName("Dark mode").setExact(true)).click();
                    page.setViewportSize(390, 844);
                }
                assertThat(again).isVisible();
                ReleaseBrowserAcceptance.accessible(page);
                page.screenshot(new Page.ScreenshotOptions().setPath(Path.of("target/briefing-email-" + theme + ".png")).setFullPage(true));
            }
            again.press("Enter");
            assertThat(panel).containsText(recipient + " · delivered · Email waiting for the delivery worker");
            assertThat(again).hasCount(0);
        }
    }
}
