package ge.opensoft.openservice;

import static ge.opensoft.openservice.Values.*;
import static com.microsoft.playwright.assertions.PlaywrightAssertions.assertThat;

import com.microsoft.playwright.*;
import java.nio.file.Path;

/** An administrator defines a duty; a reviewer previews and schedules it; the substitute decides only the matching review. */
final class ApprovalDutiesBrowserAcceptance {
    static void run(BrowserTest h) throws Exception {
        String principal="DutyBrowserOwner", deputy="DutyBrowserDeputy", suffix=id().substring(0,6), duty="Laptops "+suffix;
        try(var db=h.store.open()){
            var admin=ApprovalTest.as(db,"admin");
            for(String user:new String[]{principal,deputy})
                Service.createAccount(db,map("name",user,"role","agent","password",WorkflowSupport.PASSWORD));
            for(String summary:new String[]{"Replacement laptop "+suffix,"Server purchase "+suffix}) {
                String record=PlatformFoundationTest.record(db,"sc_request",summary);
                Approvals.request(db,"sc_request",record,admin,map("expected_revision",0,"approver",principal,"target_state","fulfilling","reason","Check "+summary));
            }
            db.connection.commit();
        }
        try(var p=Playwright.create(); var browser=p.chromium().launch(); var ac=browser.newContext(); var pc=browser.newContext(); var dc=browser.newContext()){
            var admin=ac.newPage();
            h.login(admin,"admin");
            admin.navigate(h.base()+"/admin/approval-duties");
            var create=admin.locator("form:has(input[name=operation][value=create])");
            create.getByLabel("Duty name",new Locator.GetByLabelOptions().setExact(true)).fill(duty);
            create.getByLabel("Description",new Locator.GetByLabelOptions().setExact(true)).fill("Routine laptop replacements");
            create.getByLabel("Record type").selectOption("sc_request");
            create.getByLabel("Condition (encoded query, for example short_description=Replacement laptop^priority=4)").fill("short_description=Replacement laptop "+suffix);
            MajorIncidentsBrowserAcceptance.click(admin,"Create duty");
            assertThat(admin.locator("main")).containsText(duty+" · sc_request");
            ReleaseBrowserAcceptance.accessible(admin);

            var owner=pc.newPage();
            h.login(owner,principal);
            owner.navigate(h.base()+"/account/approval-coverage");
            owner.getByLabel("Substitute username").fill(deputy);
            owner.getByLabel("Duty").selectOption(new com.microsoft.playwright.options.SelectOption().setLabel(duty+" (sc_request: short_description=Replacement laptop "+suffix+")"));
            owner.getByLabel("Last date").fill(ApprovalCoverageAcceptance.today());
            MajorIncidentsBrowserAcceptance.click(owner,"Preview coverage");
            var preview=owner.locator("#coverage-preview");
            assertThat(preview).containsText(deputy+" would see 1 of your current pending reviews; 1 would stay with you.");
            assertThat(preview).containsText("outside the duty");
            assertThat(owner.locator("main")).containsText("You have no coverage arrangements.");
            ReleaseBrowserAcceptance.accessible(owner);
            owner.screenshot(new Page.ScreenshotOptions().setPath(Path.of("target/approval-duties-preview.png")).setFullPage(true));
            MajorIncidentsBrowserAcceptance.click(owner,"Schedule coverage");
            assertThat(owner.locator("main")).containsText(deputy+" covers "+principal);
            assertThat(owner.locator("main")).containsText("Duty: "+duty);

            var cover=dc.newPage();
            h.login(cover,deputy);
            cover.navigate(h.base()+"/account/approval-coverage");
            cover.setViewportSize(390,844);
            MajorIncidentsBrowserAcceptance.click(cover,"Dark mode");
            assertThat(cover.locator("main")).containsText("Check Replacement laptop "+suffix);
            assertThat(cover.locator("main")).not().containsText("Check Server purchase "+suffix);
            ReleaseBrowserAcceptance.accessible(cover);
            cover.screenshot(new Page.ScreenshotOptions().setPath(Path.of("target/approval-duties-mobile.png")).setFullPage(true));
            MajorIncidentsBrowserAcceptance.click(cover,"Decide for "+principal);
            owner.reload();
            assertThat(owner.locator("main")).containsText(deputy+" approved for "+principal+" under "+duty);

            admin.reload();
            var article=admin.locator("article").filter(new Locator.FilterOptions().setHasText(duty+" · sc_request"));
            assertThat(article).containsText("used by 1 coverage windows");
            assertThat(article.locator("input[name=condition]")).hasAttribute("readonly",java.util.regex.Pattern.compile(".*"));
            article.getByLabel("Status").selectOption("false");
            MajorIncidentsBrowserAcceptance.click(admin,"Save "+duty);
            assertThat(article).containsText("Inactive · used by 1 coverage windows · revision 2");
            owner.reload();
            assertThat(owner.locator("main")).containsText("invalidated");
        }
    }
}
