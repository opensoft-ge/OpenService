package ge.opensoft.openservice;

import static com.microsoft.playwright.assertions.PlaywrightAssertions.assertThat;

import static ge.opensoft.openservice.Values.*;

import com.microsoft.playwright.*;
import com.microsoft.playwright.options.AriaRole;

final class IncidentClosureBrowserAcceptance {
    private static Locator button(Page page, String name) {
        return page.getByRole(
                AriaRole.BUTTON, new Page.GetByRoleOptions().setName(name).setExact(true));
    }

    static void run(BrowserTest h) throws Exception {
        String reporter = "Closure" + id().substring(0, 8);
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
            staff.navigate(h.base() + "/workspace/incident");
            staff.getByText("Incident closure policy", new Page.GetByTextOptions().setExact(true))
                    .press("Enter");
            staff.getByLabel("Days after resolution").fill("1");
            button(staff, "Save closure policy").click();
            ReleaseBrowserAcceptance.accessible(staff);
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
            staff.getByLabel("Resolution visible to affected reporters")
                    .fill("Access point replaced");
            button(staff, "Resolve and share update").click();
            employee.reload();
            assertThat(employee.locator("main")).containsText("due for automatic closure");
            assertThat(employee.locator("main")).containsText("Access point replaced");
            try (var db = h.store.open()) {
                long due =
                        ((Number)
                                        db.one(
                                                        "SELECT due_at FROM os_incident_timer WHERE"
                                                            + " incident_id=?",
                                                        incident)
                                                .get("due_at"))
                                .longValue();
                IncidentClosure.tick(db, due);
                db.connection.commit();
            }
            employee.reload();
            employee.getByLabel("Summary", new Page.GetByLabelOptions().setExact(true))
                    .fill("Wi-Fi dropped again");
            employee.getByLabel("What happened again?").fill("The access point has lost power");
            ReleaseBrowserAcceptance.accessible(employee);
            button(employee, "Create follow-up report").click();
            assertThat(employee.locator("h1")).hasText("Wi-Fi dropped again");
            employee.getByText("View the original report").press("Enter");
            assertThat(employee.locator("main")).containsText("Closed");
            employee.getByText("View the follow-up report").press("Enter");
            assertThat(employee.locator("main")).containsText("New");
        }
    }
}
