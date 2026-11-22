package ge.opensoft.openservice;

import static com.microsoft.playwright.assertions.PlaywrightAssertions.assertThat;
import static ge.opensoft.openservice.Values.*;
import static org.junit.jupiter.api.Assertions.assertEquals;

import com.microsoft.playwright.*;
import com.microsoft.playwright.options.AriaRole;

final class IncidentFamilyBrowserAcceptance {
    static void run(BrowserTest app) throws Exception {
        String reporter = "Reporter" + id().substring(0, 8);
        String parent, child, childNumber;
        try (var db = app.store.open()) {
            PlatformFoundationTest.bind(db);
            StarterDesk.install(db);
            Service.createAccount(db,map("name",reporter,"password",WorkflowSupport.PASSWORD,"role","requester"));
            db.viewerId = RecordAccess.owner(db,reporter);
            db.viewerRole = "requester";
            var report = EmployeeIncidents.create(db,reporter,map("short_description","Regional outage","description","VPN unavailable","key",id()));
            parent = report.get("incident_id").toString();
            PlatformFoundationTest.bind(db);
            var related = Service.create(db,"incident",map("short_description","West office"),"admin");
            child = related.get("sys_id").toString();
            childNumber = object(related.get("data")).get("number").toString();
            Service.update(db,"incident",Service.record(db,"incident",parent),map("state","2"),"admin","admin",null);
            db.connection.commit();
        }
        try (var playwright = Playwright.create();
             var browser = playwright.chromium().launch();
             var desk = browser.newContext();
             var mobile = browser.newContext(new Browser.NewContextOptions().setViewportSize(390,844))) {
            var staff = desk.newPage();
            app.login(staff,"admin");
            staff.navigate(app.base()+"/record/incident/"+parent);
            staff.getByRole(AriaRole.LINK,new Page.GetByRoleOptions().setName("Related incidents").setExact(true)).click();
            staff.getByLabel("Child incident number").fill(childNumber);
            button(staff,"Link incident").click();
            assertThat(staff.getByRole(AriaRole.LINK,new Page.GetByRoleOptions().setName(childNumber+" West office"))).isVisible();
            staff.getByLabel("Waiting for").selectOption("vendor");
            button(staff,"Put on hold").click();
            assertThat(staff.locator("main")).containsText("Waiting for: vendor");
            ReleaseBrowserAcceptance.accessible(staff);
            staff.getByLabel("Resolution visible to affected reporters").fill("Regional VPN restored");
            button(staff,"Resolve and share update").click();
            assertThat(staff.getByLabel("Resolution visible to affected reporters")).hasCount(0);
            var employee = mobile.newPage();
            employee.navigate(app.base()+"/login");
            employee.getByLabel("Username",new Page.GetByLabelOptions().setExact(true)).fill(reporter);
            employee.getByLabel("Password",new Page.GetByLabelOptions().setExact(true)).fill(WorkflowSupport.PASSWORD);
            employee.getByRole(AriaRole.BUTTON,new Page.GetByRoleOptions().setName("Enter your workspace")).click();
            employee.getByRole(AriaRole.HEADING,new Page.GetByRoleOptions().setName("My requests")).waitFor();
            employee.navigate(app.base()+"/reported-incidents/"+parent);
            assertThat(employee.locator("main")).containsText("Regional VPN restored");
            ReleaseBrowserAcceptance.accessible(employee);
            employee.getByLabel("Your response").fill("My VPN still fails");
            button(employee,"Reopen my report").click();
            assertThat(employee.locator("main")).containsText("In progress");
            assertThat(employee.locator("main")).containsText("My VPN still fails");
            assertThat(employee.locator("main")).not().containsText(childNumber);
            try (var db=app.store.open()) {
                assertEquals("6",object(Service.record(db,"incident",child).get("data")).get("state"));
            }
        }
    }

    private static Locator button(Page page,String name) {
        return page.getByRole(AriaRole.BUTTON,new Page.GetByRoleOptions().setName(name).setExact(true));
    }
}
