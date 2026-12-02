package ge.opensoft.openservice;

import static com.microsoft.playwright.assertions.PlaywrightAssertions.assertThat;
import static ge.opensoft.openservice.Values.*;
import static org.junit.jupiter.api.Assertions.*;

import com.microsoft.playwright.*;
import com.microsoft.playwright.options.AriaRole;
import java.nio.file.Path;

/** An administrator publishes a service; an employee finds it, follows it by keyboard and sees an outage arrive. */
final class ServiceStatusBrowserAcceptance {
    private static void press(Page page, String name) {
        page.getByRole(AriaRole.BUTTON, new Page.GetByRoleOptions().setName(name).setExact(true)).press("Enter");
    }

    static void run(BrowserTest h) throws Exception {
        String suffix = id().substring(0, 8), employee = "StatusPerson" + suffix, label = "Payroll " + suffix, ci;
        try (var db = h.store.open()) {
            PlatformFoundationTest.bind(db);
            Service.createAccount(db, map("name", employee, "role", "requester", "password", WorkflowSupport.PASSWORD));
            ci = Service.create(db, "cmdb_ci", map("short_description", "Payroll platform"), "admin").get("sys_id").toString();
            db.connection.commit();
        }
        try (var p = Playwright.create(); var browser = p.chromium().launch(); var adminContext = browser.newContext(); var employeeContext = browser.newContext()) {
            var admin = adminContext.newPage();
            h.login(admin, "admin");
            admin.navigate(h.base() + "/record/cmdb_ci/" + ci + "/outages");
            var panel = admin.locator("#status-page");
            assertThat(panel).containsText("Not shown on the employee status page.");
            admin.getByLabel("Service name shown to employees").fill(label);
            admin.getByLabel("Employee status page").selectOption("true");
            admin.getByLabel("Outage summaries").selectOption("true");
            press(admin, "Save status page settings");
            assertThat(panel).containsText("Shown to employees as " + label + ". Followers: 0.");

            var page = employeeContext.newPage();
            FulfilmentBrowserAcceptance.login(h, page, employee);
            page.getByRole(AriaRole.LINK, new Page.GetByRoleOptions().setName("Service status").setExact(true)).press("Enter");
            assertThat(page.locator("#current")).containsText("No current issues.");
            assertThat(page.locator("#services")).containsText(label + " No issues");
            page.getByRole(AriaRole.LINK, new Page.GetByRoleOptions().setName(label).setExact(true)).press("Enter");
            press(page, "Follow " + label);
            assertThat(page.locator("main")).containsText("You are following this service.");

            long begin = System.currentTimeMillis() - 60_000;
            try (var db = h.store.open()) {
                PlatformFoundationTest.bind(db);
                var body = ServiceOutagesAcceptance.body("outage", ServiceStatusAcceptance.at(begin), "");
                body.put("summary", "Payslips cannot be opened");
                ServiceOutages.save(db, ci, body, System.currentTimeMillis());
                db.connection.commit();
            }
            page.reload();
            assertThat(page.locator("main")).containsText("Current status: Outage");
            assertThat(page.locator(".status-days li").last()).hasAttribute("title", ServiceStatusAcceptance.at(begin).substring(0, 10) + ": Outage");
            page.navigate(h.base() + "/account/notifications");
            assertThat(page.locator("main")).containsText(label + ": Outage since " + ServiceStatusAcceptance.at(begin) + ".");
            page.navigate(h.base() + "/reported-incidents");
            assertThat(page.locator("main")).containsText("Current service issues");
            page.getByRole(AriaRole.LINK, new Page.GetByRoleOptions().setName("View service status")).press("Enter");
            assertThat(page.locator("#current")).containsText(label + " Outage since " + ServiceStatusAcceptance.at(begin));
            assertThat(page.locator("#current")).containsText("Payslips cannot be opened");
            assertFalse(page.content().contains("Verified actual impact"));
            ReleaseBrowserAcceptance.accessible(page);
            page.screenshot(new Page.ScreenshotOptions().setPath(Path.of("target/service-status-light.png")).setFullPage(true));

            page.getByRole(AriaRole.LINK, new Page.GetByRoleOptions().setName(label).setExact(true)).first().press("Enter");
            page.getByRole(AriaRole.BUTTON, new Page.GetByRoleOptions().setName("Dark mode").setExact(true)).click();
            page.setViewportSize(390, 844);
            ReleaseBrowserAcceptance.accessible(page);
            assertEquals(false, page.evaluate("document.documentElement.scrollWidth>window.innerWidth"));
            page.screenshot(new Page.ScreenshotOptions().setPath(Path.of("target/service-status-dark.png")).setFullPage(true));
            press(page, "Stop following " + label);
            assertThat(page.getByRole(AriaRole.BUTTON, new Page.GetByRoleOptions().setName("Follow " + label).setExact(true))).isVisible();

            admin.reload();
            assertThat(panel).containsText("Followers: 0.");
        }
    }

    /** Day marks must not rely on colour alone, and each day's date and status must be reachable without a mouse. */
    static void dayMarksWithoutColour(BrowserTest h) throws Exception {
        String suffix = id().substring(0, 8), employee = "StatusMarks" + suffix, label = "Mail " + suffix, ci;
        long begin = System.currentTimeMillis() - 60_000;
        try (var db = h.store.open()) {
            PlatformFoundationTest.bind(db);
            Service.createAccount(db, map("name", employee, "role", "requester", "password", WorkflowSupport.PASSWORD));
            ci = Service.create(db, "cmdb_ci", map("short_description", "Mail platform"), "admin").get("sys_id").toString();
            ServiceStatus.publish(db, ci, map("revision", 0, "label", label, "details", true, "published", true));
            ServiceOutages.save(db, ci, ServiceOutagesAcceptance.body("outage", ServiceStatusAcceptance.at(begin), ""), System.currentTimeMillis());
            db.connection.commit();
        }
        try (var p = Playwright.create(); var browser = p.chromium().launch(); var context = browser.newContext()) {
            var page = context.newPage();
            FulfilmentBrowserAcceptance.login(h, page, employee);
            page.navigate(h.base() + "/service-status/" + ci);
            var outage = page.locator(".status-day.status-outage").last();
            var clear = page.locator(".status-day.status-no_issues").first();
            assertThat(outage).hasCount(1);
            String cues = "el => { const s = getComputedStyle(el), b = getComputedStyle(el, '::before'), a = getComputedStyle(el, '::after');"
                    + " return [s.height, s.width, s.borderTopStyle, s.borderTopWidth, s.backgroundImage, s.outlineStyle, s.clipPath, s.maskImage, s.boxShadow,"
                    + " b.content, b.backgroundImage, b.height, a.content, a.backgroundImage, a.height].join('|'); }";
            Object outageCues = outage.evaluate(cues), clearCues = clear.evaluate(cues);
            String detail = ServiceStatusAcceptance.at(begin).substring(0, 10) + ": Outage";
            String reachable = "el => { const f = 'a[href],button,summary,input,select,[tabindex]:not([tabindex=\\'-1\\'])';"
                    + " if (el.matches(f) || el.querySelector(f)) return true;"
                    + " const shown = n => { for (; n && n !== el.parentElement; n = n.parentElement) { const s = getComputedStyle(n), r = n.getBoundingClientRect();"
                    + " if (r.width <= 1 || r.height <= 1 || s.clip !== 'auto' || s.clipPath !== 'none' || s.visibility === 'hidden') return false; } return true; };"
                    + " const w = document.createTreeWalker(el, NodeFilter.SHOW_TEXT);"
                    + " for (let t = w.nextNode(); t; t = w.nextNode()) if (t.textContent.trim() && shown(t.parentElement)) return true; return false; }";
            Object keyboard = outage.evaluate(reachable);
            assertTrue(outage.textContent().contains(detail), outage.textContent());
            assertAll(
                    () -> assertNotEquals(clearCues, outageCues, "Outage and No issues day marks differ only by colour"),
                    () -> assertEquals(true, keyboard, "The outage day's date and status are not reachable without hovering"));
        }
    }

    /** An administrator links an offering by its service; an employee following the offering sees the service's outage and its parent. */
    static void offerings(BrowserTest h) throws Exception {
        String suffix = id().substring(0, 8), employee = "OfferingPerson" + suffix, mail = "Mail " + suffix, web = "Mail web " + suffix, parent, offering;
        long begin = System.currentTimeMillis() - 60_000;
        try (var db = h.store.open()) {
            PlatformFoundationTest.bind(db);
            Service.createAccount(db, map("name", employee, "role", "requester", "password", WorkflowSupport.PASSWORD));
            parent = Service.create(db, "cmdb_ci", map("short_description", "Mail platform"), "admin").get("sys_id").toString();
            offering = Service.create(db, "cmdb_ci", map("short_description", "Webmail"), "admin").get("sys_id").toString();
            ServiceStatus.publish(db, parent, map("revision", 0, "label", mail, "details", true, "published", true));
            ServiceStatus.publish(db, offering, map("revision", 0, "label", web, "details", true, "published", true));
            db.connection.commit();
        }
        try (var p = Playwright.create(); var browser = p.chromium().launch(); var adminContext = browser.newContext(); var employeeContext = browser.newContext()) {
            var admin = adminContext.newPage();
            h.login(admin, "admin");
            admin.navigate(h.base() + "/record/cmdb_ci/" + offering + "/outages");
            admin.getByLabel("Offering of").selectOption(parent);
            press(admin, "Save status page settings");
            assertThat(admin.getByLabel("Offering of")).hasValue(parent);
            admin.navigate(h.base() + "/record/cmdb_ci/" + parent + "/outages");
            assertThat(admin.locator("#status-page")).containsText("Offerings of this service: " + web + ".");
            var page = employeeContext.newPage();
            FulfilmentBrowserAcceptance.login(h, page, employee);
            page.navigate(h.base() + "/service-status/" + offering);
            press(page, "Follow " + web);

            admin.getByLabel("Outage summary").fill("Mail servers unreachable");
            admin.getByLabel("Begin (UTC)").fill(ServiceStatusAcceptance.at(begin));
            admin.getByLabel("Observed evidence").fill("Every mailbox times out");
            press(admin, "Record outage evidence");
            assertThat(admin.locator("main")).containsText("Affected offerings: " + web + ".");
            assertThat(admin.getByRole(AriaRole.BUTTON, new Page.GetByRoleOptions().setName("Remove " + web + " from Mail servers unreachable"))).isVisible();

            page.reload();
            assertThat(page.locator("main")).containsText("Current status: Outage");
            assertThat(page.locator("main")).containsText("Part of " + mail + ".");
            page.getByRole(AriaRole.LINK, new Page.GetByRoleOptions().setName(mail).setExact(true)).press("Enter");
            assertThat(page.locator("main")).containsText("Offerings");
            assertThat(page.locator("main")).containsText(web + " Outage");
            ReleaseBrowserAcceptance.accessible(page);
            page.getByRole(AriaRole.BUTTON, new Page.GetByRoleOptions().setName("Dark mode").setExact(true)).click();
            page.setViewportSize(390, 844);
            ReleaseBrowserAcceptance.accessible(page);
            assertEquals(false, page.evaluate("document.documentElement.scrollWidth>window.innerWidth"));
            page.screenshot(new Page.ScreenshotOptions().setPath(Path.of("target/service-offerings-dark.png")).setFullPage(true));
            page.navigate(h.base() + "/account/notifications");
            assertThat(page.locator("main")).containsText(web + ": Outage since " + ServiceStatusAcceptance.at(begin) + ".");

            // Staff narrow the outage on the service; the offering's page then shows the inherited entry gone.
            admin.getByLabel("Why " + web + " is not affected").fill("Webmail uses the standby cluster");
            press(admin, "Remove " + web + " from Mail servers unreachable");
            assertThat(admin.locator("main")).not().containsText("Affected offerings:");
            page.navigate(h.base() + "/service-status/" + offering);
            assertThat(page.locator("main")).containsText("Current status: No issues");
            ReleaseBrowserAcceptance.accessible(admin);
        }
    }
}
