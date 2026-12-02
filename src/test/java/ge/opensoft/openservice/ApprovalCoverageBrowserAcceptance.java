package ge.opensoft.openservice;

import static ge.opensoft.openservice.Values.*;
import static com.microsoft.playwright.assertions.PlaywrightAssertions.assertThat;
import com.microsoft.playwright.*;
import com.microsoft.playwright.options.AriaRole;
import java.nio.file.Path;

final class ApprovalCoverageBrowserAcceptance {
    static void run(BrowserTest h) throws Exception {
        String principal="LeaveBrowserOwner",deputy="LeaveBrowserDeputy";
        String record;
        try(var db=h.store.open()){
            var admin=ApprovalTest.as(db,"admin");
            for(String user:new String[]{principal,deputy})
                Service.createAccount(db,map("name",user,"role","agent","password",WorkflowSupport.PASSWORD));
            record=PlatformFoundationTest.record(db,"sc_request","New laptop for accounts");
            Approvals.request(db,"sc_request",record,admin,map("expected_revision",0,"approver",principal,"target_state","fulfilling","reason","Check equipment budget"));
            db.connection.commit();
        }
        try(var p=Playwright.create(); var browser=p.chromium().launch(); var pc=browser.newContext();var dc=browser.newContext()){
            var owner=pc.newPage();h.login(owner,principal);owner.navigate(h.base()+"/account/approvals");
            owner.getByRole(AriaRole.LINK,new Page.GetByRoleOptions().setName("Manage approval coverage")).press("Enter");
            owner.getByLabel("Substitute username").fill(deputy);
            owner.getByLabel("Record type").selectOption("sc_request");
            owner.getByLabel("Last date").fill(ApprovalCoverageAcceptance.today());
            MajorIncidentsBrowserAcceptance.click(owner,"Schedule coverage");
            assertThat(owner.locator("main")).containsText(deputy+" covers "+principal);
            ReleaseBrowserAcceptance.accessible(owner);
            owner.screenshot(new Page.ScreenshotOptions().setPath(Path.of("target/approval-coverage-desktop.png")).setFullPage(true));
            var cover=dc.newPage();h.login(cover,deputy);cover.navigate(h.base()+"/account/approval-coverage");
            cover.setViewportSize(390,844);
            MajorIncidentsBrowserAcceptance.click(cover,"Dark mode");
            assertThat(cover.locator("main")).containsText("Check equipment budget");
            ReleaseBrowserAcceptance.accessible(cover);
            cover.screenshot(new Page.ScreenshotOptions().setPath(Path.of("target/approval-coverage-mobile.png")).setFullPage(true));
            cover.getByLabel("Review comment (required for rejection)").fill("Reviewed the budget");
            MajorIncidentsBrowserAcceptance.click(cover,"Decide for "+principal);
            assertThat(cover.locator("main")).containsText("Decided by "+deputy+" on behalf of "+principal);
            owner.reload();
            assertThat(owner.locator("main")).containsText(deputy+" approved for "+principal);
            MajorIncidentsBrowserAcceptance.click(owner,"Revoke coverage");
            assertThat(owner.locator("main")).containsText("revoked");
            cover.navigate(h.base()+"/account/approval-coverage");
            assertThat(cover.locator("main")).containsText("No pending reviews");
        }
    }
}
