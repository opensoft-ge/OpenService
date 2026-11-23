package ge.opensoft.openservice;

import static com.microsoft.playwright.assertions.PlaywrightAssertions.assertThat;

import static ge.opensoft.openservice.Values.*;

import com.microsoft.playwright.*;
import com.microsoft.playwright.options.AriaRole;

final class CallerInformationBrowserAcceptance {
    private static Locator button(Page page, String name) {
        return page.getByRole(
                AriaRole.BUTTON, new Page.GetByRoleOptions().setName(name).setExact(true));
    }

    static void run(BrowserTest h) throws Exception {
        String reporter = "Caller" + id().substring(0, 8);
        try (var db = h.store.open()) {
            PlatformFoundationTest.bind(db);
            StarterDesk.install(db);
            Service.createAccount(
                    db,
                    map(
                            "name",
                            reporter,
                            "role",
                            "requester",
                            "password",
                            WorkflowSupport.PASSWORD));
            db.connection.commit();
        }
        try (var p = Playwright.create();
                var browser = p.chromium().launch();
                var desk = browser.newContext();
                var phone =
                        browser.newContext(
                                new Browser.NewContextOptions().setViewportSize(390, 844))) {
            Page staff = desk.newPage(), employee = phone.newPage();
            h.login(staff, "admin");
            FulfilmentBrowserAcceptance.login(h, employee, reporter);
            employee.navigate(h.base() + "/reported-incidents");
            employee.getByLabel("What stopped working?").fill("Wi-Fi in meeting room");
            employee.getByLabel("What happened?").fill("Connection drops");
            button(employee, "Send to service desk").click();
            String url = employee.url(), incident = url.substring(url.lastIndexOf('/') + 1);
            try (var db = h.store.open()) {
                PlatformFoundationTest.bind(db);
                Service.update(
                        db,
                        "incident",
                        Service.record(db, "incident", incident),
                        map("state", "2"),
                        "admin",
                        "admin",
                        null);
                db.connection.commit();
            }
            staff.navigate(h.base() + "/record/incident/" + incident + "/family");
            staff.getByLabel("Question for the reporter").fill("Which office lost Wi-Fi?");
            ReleaseBrowserAcceptance.accessible(staff);
            button(staff, "Ask caller and put on hold").click();
            assertThat(staff.locator("main")).containsText("Waiting for the reporter.");
            employee.navigate(h.base() + "/account/notifications");
            employee.locator("article")
                    .filter(
                            new Locator.FilterOptions()
                                    .setHasText("The service desk needs information"))
                    .getByText("Review related work")
                    .click();
            assertThat(employee.locator("main")).containsText("Which office lost Wi-Fi?");
            assertThat(employee.locator("main")).containsText("The desk needs your reply");
            ReleaseBrowserAcceptance.accessible(employee);
            employee.getByLabel("Message visible to the reporter and service desk")
                    .fill("The west office.");
            button(employee, "Post public reply").click();
            assertThat(employee.locator("main")).containsText("In progress");
            assertThat(employee.locator("main")).containsText("The west office.");
            assertThat(employee.getByText("The desk needs your reply")).hasCount(0);
            staff.navigate(h.base() + "/account/notifications");
            staff.locator("article")
                    .filter(new Locator.FilterOptions().setHasText("A caller responded"))
                    .first()
                    .getByText("Review related work")
                    .click();
            assertThat(staff).hasURL(h.base() + "/record/incident/" + incident + "/family");
            assertThat(staff.getByLabel("Question for the reporter")).isVisible();
        }
    }
}
