# Correct a published knowledge article

A reader who finds outdated instructions can follow the correction from the article where the problem occurred. An editor can publish a fix through the existing draft review. The reader can then accept that publication or explain what still needs work.

## Reader and editor walkthrough

1. Open **Knowledge**, select a published article, choose **No** under **Was this article helpful?**, and describe the problem. **Your correction requests** shows the status. Submitting the same feedback again keeps the existing task.
2. As an administrator, open **Knowledge → Article corrections** and claim the task. The queue shows the reader's original details, source version and current editor. Another administrator can return it to the queue if its owner is unavailable.
3. Follow **Open article draft**, edit the instructions, then review and publish the draft through the article’s existing publication controls. Readers continue to see the previous publication until the new version goes live.
4. Return to the queue, enter an explanation for the reader and confirm the corrected version. The title or body must differ from the reported publication. An editor can also close a report with an explanation when the article needs no change. The article’s separate editorial review note is private.
5. As the reporting reader, reopen the article to read the outcome. **Accept published correction** closes the receipt against the version on screen. **Request more work** returns the issue to the queue with your explanation. After a rejection, an editor must publish a further change before offering the fix again. Older receipts are available through **Older corrections**.

## Operator and API behavior

Schema migration 113 creates correction tasks for existing unreviewed negative feedback. Previously reviewed feedback keeps its history. Only one editor can claim a given revision. If the reader edits the original feedback, the previous editor must reload before acting. Changing the vote to helpful withdraws its task. Reader receipts are scoped to the signed-in account and the currently accessible article. Employee receipts exclude private editorial notes.

Administrators can list active work with `GET /api/openservice/knowledge-corrections?offset=0`. A page contains up to 50 tasks. POST to the same route with `feedback_id`, `revision` and an `operation` of `claim`, `release`, `decline` or `address`. Both closing actions require a reader-facing `response`. Addressing also requires the eligible published `version` listed by the queue.

Readers use `GET /api/openservice/knowledge/{id}?correction_offset=0` for the article and up to 20 of their receipts. POST `accept_correction` or `reopen_correction` to `/api/openservice/knowledge/{id}/feedback` with the feedback ID and correction revision. Reopening requires a `reason`. A stale action returns HTTP 409. Correction decisions record actor, task and version in the security event journal.

## Compatibility and next work

**OS-KM-FEEDBACK-01** extends the existing knowledge feedback and publication workflows. The comparison uses the Brazil Knowledge Management documentation and the November 2026 Brazil Patch 2 release announcement. OpenService uses its existing administrator role and article page for this handoff. ServiceNow additionally documents ownership-group or article-author routing, configurable feedback triggers, requests for clarification, notifications and further resolution types. [Actionable knowledge feedback](https://www.servicenow.com/docs/r/servicenow-platform/knowledge-management/actionable-knowledge-feedback.html) · [Review and reassign a feedback task](https://www.servicenow.com/docs/r/servicenow-platform/knowledge-management/review-reassign-feedback-task.html) · [Configure actionable feedback](https://www.servicenow.com/docs/r/servicenow-platform/knowledge-management/configure-act-know-feedback-properties.html)

**OS-KM-FEEDBACK-02** tracks delegated ownership, clarification and notifications. **OS-KM-FEEDBACK-03** tracks permission-checked conversational feedback and article creation from unsuccessful searches. The existing article assistant remains available on the article. This pass adds no model-driven editorial decisions. The product-wide depth estimate needs a separate catalog review. [Knowledge ownership groups](https://www.servicenow.com/docs/r/servicenow-platform/knowledge-management/enable-ownership-group.html) · [Virtual Agent article feedback](https://www.servicenow.com/docs/r/servicenow-platform/knowledge-management/create-article-feedback-agent.html)

## Verification

The acceptance journeys use HTTP on SQLite and PostgreSQL and two browser sessions for the reader and editor. They exercise simultaneous claims, role loss, stale submissions, unpublished edits, unchanged publications, rejection and acceptance, receipt pagination and private article access. The migration test opens a version 112 database, applies and rolls back the upgrade, then reapplies it and checks the saved task after reopening the database.

A Docker Compose run on PostgreSQL submitted the report twice, published the correction, restarted the application and restored its database into a second installation. The original reader reopened the restored correction, the editor published version three, and the reader accepted it once. The second reader could neither see nor accept that receipt. A separate restore drill upgraded the previous application image from schema 112 to 113. The runtime in this pass was Java 27 and Spring Boot 4.2.0. [HTTP acceptance](../src/test/java/ge/opensoft/openservice/KnowledgeCorrectionAcceptance.java) · [Browser acceptance](../src/test/java/ge/opensoft/openservice/KnowledgeCorrectionBrowserAcceptance.java) · [Migration tests](../src/test/java/ge/opensoft/openservice/MigrationsTest.java)

The isolated change passed 2,139 Java tests, including 172 Chromium and 170 migration cases, plus 35 Python operator tests. Fresh JaCoCo data from the full suite covered every executable line, branch and method in the four changed Java files (3,706 lines, 3,291 branches and 59 methods). Across the Java application the counts were 24,411 lines, 18,710 branches and 1,835 methods, with zero missed. The four browser scripts passed their separate coverage checks. With the existing local enterprise changes included, 2,143 Java tests passed with zero skipped.
