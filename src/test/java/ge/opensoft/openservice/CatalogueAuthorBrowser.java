package ge.opensoft.openservice;

import static com.microsoft.playwright.assertions.PlaywrightAssertions.assertThat;

import static ge.opensoft.openservice.Values.*;

import com.microsoft.playwright.*;
import com.microsoft.playwright.options.AriaRole;

final class CatalogueAuthorBrowser {
    private static Locator named(Page p, AriaRole role, String name) {
        return p.getByRole(role, new Page.GetByRoleOptions().setName(name).setExact(true));
    }

    static void run(BrowserTest h) throws Exception {
        String author = "Author" + id().substring(0, 9),
                name = "Desk equipment " + id().substring(0, 5),
                item;
        try (var db = h.store.open()) {
            String admin = PlatformFoundationTest.bind(db);
            Service.createAccount(
                    db,
                    map("name", author, "role", "requester", "password", WorkflowSupport.PASSWORD));
            item =
                    Catalogue.save(db, admin, "", CatalogueAcceptance.offering(name, 0, true))
                            .get("offering_id")
                            .toString();
            db.connection.commit();
        }
        String group = DashboardsAcceptance.group(h.store, "Equipment owners", author);
        try (var playwright = Playwright.create();
                var browser = playwright.chromium().launch();
                var desktop = browser.newContext();
                var mobile =
                        browser.newContext(
                                new Browser.NewContextOptions().setViewportSize(390, 844))) {
            var admin = desktop.newPage();
            var employee = mobile.newPage();
            h.login(admin, "admin");
            FulfilmentBrowserAcceptance.login(h, employee, author);
            admin.navigate(h.base() + "/admin/catalogue/" + item);
            named(admin, AriaRole.LINK, "Assign offering authors").click();
            admin.getByLabel("Author group").selectOption(group);
            named(admin, AriaRole.BUTTON, "Save author assignment").click();
            ReleaseBrowserAcceptance.accessible(admin);
            employee.navigate(h.base() + "/catalogue");
            named(employee, AriaRole.LINK, "My assigned offerings").click();
            named(employee, AriaRole.LINK, name).click();
            named(employee, AriaRole.BUTTON, "Check out offering").click();
            assertThat(employee.getByLabel("Offering name")).hasCount(0);
            employee.getByLabel("Draft description").fill("Allow two days for delivery.");
            named(employee, AriaRole.BUTTON, "Save working copy").click();
            ReleaseBrowserAcceptance.accessible(employee);
            employee.getByLabel("Review reason").fill("The depot needs two days.");
            named(employee, AriaRole.BUTTON, "Submit to publisher").click();
            assertThat(employee.locator("main"))
                    .containsText("Awaiting independent publication review");
            admin.navigate(h.base() + "/admin/catalogue");
            var queue =
                    admin.locator("section")
                            .filter(
                                    new Locator.FilterOptions()
                                            .setHas(
                                                    admin.getByRole(
                                                            AriaRole.HEADING,
                                                            new Page.GetByRoleOptions()
                                                                    .setName(
                                                                            "Awaiting publication"
                                                                                + " review"))));
            queue.getByText(name, new Locator.GetByTextOptions().setExact(true)).click();
            admin.getByLabel("Reason").fill("Confirmed with depot");
            named(admin, AriaRole.BUTTON, "Approve and publish").click();
            employee.reload();
            assertThat(employee.locator("main")).containsText("Confirmed with depot");
            employee.navigate(h.base() + "/catalogue/" + item);
            assertThat(employee.locator("main")).containsText("Allow two days for delivery.");
            named(employee, AriaRole.BUTTON, "Submit service request").click();
            assertThat(employee.locator("main")).containsText(name);
        }
    }
}
