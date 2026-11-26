package ge.opensoft.openservice;

import static com.microsoft.playwright.assertions.PlaywrightAssertions.assertThat;

import static ge.opensoft.openservice.Values.*;

import com.microsoft.playwright.*;
import com.microsoft.playwright.options.AriaRole;

final class KnowledgeCorrectionBrowserAcceptance {
    static void run(BrowserTest h) throws Exception {
        String viewer = "Correction" + id().substring(0, 8),
                title = "Printer location " + id().substring(0, 6),
                article;
        try (var db = h.store.open()) {
            String admin = PlatformFoundationTest.bind(db);
            Service.createAccount(
                    db,
                    map("name", viewer, "role", "requester", "password", WorkflowSupport.PASSWORD));
            article = KnowledgeSearchAcceptance.article(db, admin, title, "Ask at office A.");
            db.connection.commit();
        }
        try (var playwright = Playwright.create();
                var browser = playwright.chromium().launch();
                var desk = browser.newContext();
                var phone =
                        browser.newContext(
                                new Browser.NewContextOptions().setViewportSize(390, 844))) {
            var reader = phone.newPage();
            var editor = desk.newPage();
            FulfilmentBrowserAcceptance.login(h, reader, viewer);
            reader.navigate(h.base() + "/knowledge/" + article);
            reader.getByLabel("Was this article helpful?").selectOption("false");
            reader.getByLabel("Feedback details").fill("Office A is closed.");
            reader.getByRole(AriaRole.BUTTON, new Page.GetByRoleOptions().setName("Save feedback"))
                    .click();
            assertThat(reader.locator("main")).containsText("Waiting for an editor");
            ReleaseBrowserAcceptance.accessible(reader);
            h.login(editor, "admin");
            editor.navigate(h.base() + "/knowledge");
            editor.getByText("Article corrections", new Page.GetByTextOptions().setExact(true))
                    .click();
            Locator work =
                    editor.locator("section.panel")
                            .filter(new Locator.FilterOptions().setHasText(title));
            work.getByText("Claim correction").click();
            assertThat(work).containsText("Assigned to admin");
            work.getByLabel("Question for the reader").fill("Where is the new desk?");
            work.getByText("Ask for clarification").press("Enter");
            assertThat(work).containsText("Waiting for the reader’s reply");
            ReleaseBrowserAcceptance.accessible(editor);
            reader.navigate(h.base() + "/account/notifications");
            reader.getByText("Review related work").click();
            assertThat(reader.locator("main")).containsText("Where is the new desk?");
            ReleaseBrowserAcceptance.accessible(reader);
            String receiptUrl = reader.url();
            reader.getByLabel("Your reply to the editor").fill("Reception confirmed office B.");
            reader.getByText("Send reply").press("Enter");
            assertThat(reader.locator("main")).containsText("Under editorial review");
            assertThat(reader).hasURL(receiptUrl);
            editor.reload();
            assertThat(work).containsText("Reception confirmed office B.");
            work.getByRole(
                            AriaRole.LINK,
                            new Locator.GetByRoleOptions().setName("Open article draft"))
                    .click();
            editor.locator("[name='text']").fill("Ask at office B.");
            editor.getByRole(AriaRole.BUTTON, new Page.GetByRoleOptions().setName("Save changes"))
                    .click();
            reader.reload();
            assertThat(reader.locator("main")).containsText("Ask at office A.");
            editor.navigate(h.base() + "/record/kb_knowledge/" + article);
            editor.getByText("Review draft for publication").click();
            editor.getByLabel("Confirm publishing this reviewed draft to workspace readers")
                    .check();
            editor.getByRole(
                            AriaRole.BUTTON,
                            new Page.GetByRoleOptions().setName("Publish reviewed draft"))
                    .click();
            editor.navigate(h.base() + "/admin/knowledge/corrections");
            work.getByLabel("Published correction for the reader")
                    .fill("The desk has moved to office B.");
            work.getByText("Confirm correction in version 2").click();
            assertThat(work).hasCount(0);
            reader.reload();
            assertThat(reader.locator("main")).containsText("Addressed in published version 2");
            assertThat(reader.locator("main")).containsText("The desk has moved to office B.");
            assertThat(reader.locator("main")).containsText("Ask at office B.");
            reader.getByRole(
                            AriaRole.BUTTON,
                            new Page.GetByRoleOptions().setName("Accept published correction"))
                    .click();
            assertThat(reader.locator("main"))
                    .containsText("You accepted the correction in version 2");
            ReleaseBrowserAcceptance.accessible(reader);
        }
    }
}
