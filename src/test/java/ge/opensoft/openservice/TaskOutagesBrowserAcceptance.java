package ge.opensoft.openservice;

import static com.microsoft.playwright.assertions.PlaywrightAssertions.assertThat;
import static ge.opensoft.openservice.Values.*;
import static org.junit.jupiter.api.Assertions.*;

import com.microsoft.playwright.*;
import com.microsoft.playwright.options.AriaRole;
import java.nio.file.Path;

/** An agent opens an incident, records the outage it describes on the affected item by keyboard, and finds the incident on the item's outage page. */
final class TaskOutagesBrowserAcceptance {
    private static void press(Page page, String name) {
        page.getByRole(AriaRole.BUTTON, new Page.GetByRoleOptions().setName(name).setExact(true)).press("Enter");
    }

    static void run(BrowserTest h) throws Exception {
        String suffix = id().substring(0, 8), agent = "OutageAgent" + suffix, label = "Payroll portal " + suffix, ci, incident, number;
        try (var db = h.store.open()) {
            PlatformFoundationTest.bind(db);
            Service.createAccount(db, map("name", agent, "role", "agent", "password", WorkflowSupport.PASSWORD));
            ci = Service.create(db, "cmdb_ci", map("short_description", label), "admin").get("sys_id").toString();
            var created = Service.create(db, "incident", map("short_description", "Payslips will not open " + suffix), "admin");
            incident = created.get("sys_id").toString();
            number = object(created.get("data")).get("number").toString();
            db.connection.commit();
        }
        try (var p = Playwright.create(); var browser = p.chromium().launch(); var context = browser.newContext()) {
            var page = context.newPage();
            FulfilmentBrowserAcceptance.login(h, page, agent);
            page.navigate(h.base() + "/record/incident/" + incident);
            page.getByRole(AriaRole.LINK, new Page.GetByRoleOptions().setName("Outages").setExact(true)).press("Enter");
            assertThat(page.locator("#linked-outages")).containsText("No outages are linked to this record.");
            page.getByLabel("Find the affected configuration item").fill(label);
            press(page, "Search configuration items");
            page.getByLabel("Configuration item", new Page.GetByLabelOptions().setExact(true)).selectOption(ci);
            page.getByLabel("Outage summary").fill("Payslips fail");
            page.getByLabel("Begin (UTC)").fill(ServiceStatusAcceptance.at(System.currentTimeMillis() - 120_000));
            page.getByLabel("Observed evidence").fill("Every download returns an error");
            press(page, "Record outage and link it");
            assertThat(page.locator("#linked-outages")).containsText(label + ": Payslips fail");
            assertThat(page.locator("#linked-outages")).containsText("recorded from this record");
            ReleaseBrowserAcceptance.accessible(page);
            page.getByRole(AriaRole.BUTTON, new Page.GetByRoleOptions().setName("Dark mode").setExact(true)).click();
            page.setViewportSize(390, 844);
            ReleaseBrowserAcceptance.accessible(page);
            assertEquals(false, page.evaluate("document.documentElement.scrollWidth>window.innerWidth"));
            page.screenshot(new Page.ScreenshotOptions().setPath(Path.of("target/task-outages-dark.png")).setFullPage(true));
            page.getByRole(AriaRole.LINK, new Page.GetByRoleOptions().setName("Record recovery or changes on " + label)).press("Enter");
            assertThat(page.locator("main")).containsText("Linked records: " + number + " (recorded from it).");
            page.getByRole(AriaRole.LINK, new Page.GetByRoleOptions().setName(number).setExact(true)).press("Enter");
            assertThat(page).hasURL(java.util.regex.Pattern.compile(".*/record/incident/" + incident + "$"));
        }
    }
}
