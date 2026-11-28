# Correct a published knowledge article

A reader who finds outdated instructions can follow the correction from the article where the problem occurred. An editor can publish a fix through the existing draft review. The reader can then accept that publication or explain what still needs work.

## Reader and editor walkthrough

1. Open **Knowledge**, select a published article, choose **No** under **Was this article helpful?**, and describe the problem. **Your correction requests** shows the status. Submitting the same feedback again keeps the existing task.
2. As an administrator, open **Knowledge → Article corrections** and claim the task. The queue shows the reader's original details, source version and current editor. Another administrator can return it to the queue if its owner is unavailable.
3. If the report is unclear, enter a **Question for the reader** and choose **Ask for clarification**. The task stays assigned and shows **Waiting for the reader’s reply**. The reporting reader can open **Review related work** from their notification inbox or visit the article directly. **Send reply** returns the task to the assigned editor. The editor sees the answer alongside the initial report.
4. Follow **Open article draft**, edit the instructions, then review and publish the draft through the article’s existing publication controls. Readers continue to see the previous publication until the new version goes live.
5. Return to the queue, enter an explanation for the reader and confirm the corrected version. The title or body must differ from the reported publication. An editor can also close a report with an explanation when the article needs no change. The article’s separate editorial review note is private.
6. As the reporting reader, reopen the article to read the outcome. **Accept published correction** closes the receipt against the version on screen. **Request more work** returns the issue to the queue with your explanation. After a rejection, an editor must publish a further change before offering the fix again. Older receipts are available through **Older corrections**.

## Operator and API behavior

Schema migration 113 creates correction tasks for existing unreviewed negative feedback. Previously reviewed feedback keeps its history. Only one editor can claim a given revision. If the reader edits the original feedback, the previous editor must reload before acting. Changing the vote to helpful withdraws its task. Reader receipts are scoped to the signed-in account and the currently accessible article. Employee receipts exclude private editorial notes.

Administrators can list active work with `GET /api/openservice/knowledge-corrections?offset=0`. A page contains up to 50 tasks. POST to the same route with `feedback_id`, `revision` and an `operation` of `claim`, `release`, `ask`, `decline` or `address`. Asking requires a `question`. Both closing actions require a reader-facing `response`. Addressing also requires the eligible published `version` listed by the queue.

Readers use `GET /api/openservice/knowledge/{id}?correction_offset=0` for the article and up to 20 of their receipts. POST `accept_correction`, `reopen_correction` or `reply` to `/api/openservice/knowledge/{id}/feedback` with the feedback ID and correction revision. Reopening requires a `reason`; replying requires an `answer`. A stale action returns HTTP 409. Correction decisions record actor, task and version in the security event journal.

## Clarification contract

Schema 116 adds the latest question and answer to each correction. Existing assignments, decisions and revisions survive the upgrade. The editor can ask again after a reply. Each new question replaces the previous exchange. A change to the original vote or its details starts a new review and clears the exchange.

| Action | Who can take it | Result |
| --- | --- | --- |
| Post `ask` with a `question` to the corrections queue | The assigned editor on a working correction with a current workspace publication | The task enters `awaiting_reader`. An active reader with business notifications enabled receives a generic inbox message and a link to their receipt. |
| Post `reply` with an `answer` to the article feedback route | The original reader with current access to the article | The task returns to `working` with its existing owner. The response includes the receipt page for that correction. |
| Post `release` while waiting | A current editorial administrator | The task returns to the open queue. Its outstanding question is cancelled and the old reply form becomes stale. |

Each action includes the feedback ID and correction revision. Questions and answers accept 1 to 2,000 characters, excluding blank-only text and NUL. Reusing an earlier revision returns HTTP 409. Asking leaves feedback review and article publication decisions with the editor. A reader who disables business notifications can still answer on the article. The inbox link checks receipt ownership and current publication visibility, locates the right page in the reader’s history and opens the correction. The inbox and security journal omit the question and answer text.

## Compatibility and next work

**OS-KM-FEEDBACK-01** extends the existing knowledge feedback and publication workflows. The comparison uses the Brazil Knowledge Management documentation and the November 2026 Brazil Patch 2 release announcement. OpenService uses its existing administrator role and article page for this handoff. ServiceNow additionally documents ownership-group or article-author routing, configurable feedback triggers, requests for clarification, notifications and further resolution types. [Actionable knowledge feedback](https://www.servicenow.com/docs/r/servicenow-platform/knowledge-management/actionable-knowledge-feedback.html) · [Review and reassign a feedback task](https://www.servicenow.com/docs/r/servicenow-platform/knowledge-management/review-reassign-feedback-task.html) · [Configure actionable feedback](https://www.servicenow.com/docs/r/servicenow-platform/knowledge-management/configure-act-know-feedback-properties.html)

**OS-KM-FEEDBACK-02** now covers portal clarification and an in-app question notification. Delegated ownership and email delivery remain open. **OS-KM-FEEDBACK-03** tracks permission-checked conversational feedback and article creation from unsuccessful searches. The existing article assistant remains available on the article. This pass adds no model-driven editorial decisions. The product-wide depth estimate needs a separate catalog review. [Knowledge ownership groups](https://www.servicenow.com/docs/r/servicenow-platform/knowledge-management/enable-ownership-group.html) · [Virtual Agent article feedback](https://www.servicenow.com/docs/r/servicenow-platform/knowledge-management/create-article-feedback-agent.html)

## Verification of the original publication workflow

The acceptance journeys use HTTP on SQLite and PostgreSQL and two browser sessions for the reader and editor. They exercise simultaneous claims, role loss, stale submissions, unpublished edits, unchanged publications, rejection and acceptance, receipt pagination and private article access. The migration test opens a version 112 database, applies and rolls back the upgrade, then reapplies it and checks the saved task after reopening the database.

A Docker Compose run on PostgreSQL submitted the report twice, published the correction, restarted the application and restored its database into a second installation. The original reader reopened the restored correction, the editor published version three, and the reader accepted it once. The second reader could neither see nor accept that receipt. A separate restore drill upgraded the previous application image from schema 112 to 113. The runtime in this pass was Java 27 and Spring Boot 4.2.0. [HTTP acceptance](../src/test/java/ge/opensoft/openservice/KnowledgeCorrectionAcceptance.java) · [Browser acceptance](../src/test/java/ge/opensoft/openservice/KnowledgeCorrectionBrowserAcceptance.java) · [Migration tests](../src/test/java/ge/opensoft/openservice/MigrationsTest.java)

The isolated change passed 2,139 Java tests, including 172 Chromium and 170 migration cases, plus 35 Python operator tests. Fresh JaCoCo data from the full suite covered every executable line, branch and method in the four changed Java files (3,706 lines, 3,291 branches and 59 methods). Across the Java application the counts were 24,411 lines, 18,710 branches and 1,835 methods, with zero missed. The four browser scripts passed their separate coverage checks. With the existing local enterprise changes included, 2,143 Java tests passed with zero skipped.

## Clarification research and runtime, 26 November 2026

The comparison target is the Brazil family, with Patch 2 confirmed as GA. Applicability of a later patch or a separately versioned Store application remains unverified. The Brazil procedure lets an editor ask the submitter for more information and distinguishes submitter-facing questions from internal work notes. OpenService delivers its question through the article and native inbox. Follow-up work covers email and group administration. [Feedback in Agent Workspace](https://www.servicenow.com/docs/r/servicenow-platform/knowledge-management/respond-feedback-workspace.html) · [Knowledge ownership groups](https://www.servicenow.com/docs/r/servicenow-platform/knowledge-management/enable-ownership-group.html)

Current account and publication access are prerequisites for the reader journey. Portal replies do not grant permission to review or publish articles. Native account onboarding and recovery retain their existing platform gates. [Platform foundations](platform-foundations.md) · [Group role inheritance](https://www.servicenow.com/docs/r/platform-administration/user-administration/t_AssignRoleToGroup.html) · [Authorization guidance](https://cheatsheetseries.owasp.org/cheatsheets/Authorization_Cheat_Sheet.html)

The build and CI target Eclipse Temurin 27.0.1.1+4 with Spring Boot 4.2.0. The pinned Linux image manifests contain this patch for AMD64, PPC64LE and S390X. On ARM64, the Docker build installs the corresponding checksum-verified upstream JDK and JRE archives. [Temurin release](https://github.com/adoptium/temurin27-binaries/releases/tag/jdk-27.0.1.1%2B4) · [Spring Boot requirements](https://docs.spring.io/spring-boot/system-requirements.html)

### Acceptance evidence

Run the feature checks with Temurin 27.0.1.1+4, Chromium, the browser test dependencies and PostgreSQL available.

```sh
npm ci --prefix tools/browser-coverage --ignore-scripts --no-audit --no-fund
./mvnw -B '-Dtest=WorkflowTest#knowledgeCorrectionJourney,PostgresWorkflowTest#knowledgeCorrectionJourney,BrowserTest#knowledgeCorrectionHandoff,MigrationsTest#clarificationUpgradePreservesAssignedCorrections' test
```

The full suite on the patched JDK passed 2,151 distinct Java tests with zero failures, errors or skips. It included 174 Chromium tests and 176 migration cases. The 35 operator-script tests and exact browser JavaScript checks also passed. The isolated Maven test runs shared the same clean compilation. Their test identities were checked for duplicates and omissions before merging JaCoCo execution data for the clean verification build. To reproduce the suite without sharding, run `sh scripts/verify.sh`.

| Production Java file | Executable lines | Branches | Methods |
| --- | ---: | ---: | ---: |
| KnowledgeCorrections.java | 141/141 | 61/61 | 9/9 |
| Migrations.java | 536/536 | 262/262 | 3/3 |
| NoticeTargets.java | 22/22 | 20/20 | 3/3 |
| WebController.java | 3,117/3,117 | 3,011/3,011 | 46/46 |
| Whole application | 24,787/24,787 | 18,920/18,920 | 1,862/1,862 |

The two changed Thymeleaf templates were exercised through the reader and editor forms. Chromium checked both themes in a mobile reader viewport and a desktop editor viewport, submitted the question and reply with the keyboard, followed the inbox link and accepted the corrected publication. The HTTP cases cover notification preferences, lost article access, peer denial, cancelled questions, stale submissions and receipt pagination. The schema upgrade preserves a previously claimed correction on both supported databases.

On ARM64 Docker Compose with PostgreSQL 17, the original reader followed the inbox link, found their question after an application restart and answered it. A peer received HTTP 404. A repeated reply received HTTP 409. The editor published the correction and the reader accepted version two. Both fields accepted 2,000 characters and rejected empty, oversized and NUL-containing input. A separate backup/restore drill upgraded schema 115 to 116, preserving records, configuration, attachment bytes and private access.

The local Docker build used a loopback mirror of the two official Temurin archives after direct BuildKit downloads stalled. The Dockerfile verified both upstream SHA-256 checksums. The running ARM64 container reported 27.0.1.1+4. The AMD64 build definition passed Docker’s static check. The runtime walkthrough was performed on ARM64.

QA against `9da2749` found that a reply to an older question could send the reader back to the first page. The API now returns the page containing the answered receipt and the browser returns to its anchor. Runtime qualification also caught the missing ARM64 entry in the patch-specific upstream image and Maven Enforcer’s normalized patch number. After those repairs the complete review found no further defects in the change.
