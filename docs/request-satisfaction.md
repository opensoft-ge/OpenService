# Satisfaction surveys for fulfilled requests

A desk administrator can ask employees about the service they received. Each invitation belongs to the person who requested the work and keeps the wording in effect when the desk completed it. The administrator can see responses alongside request numbers.

## Run a desk survey

1. Open **My requests → Request satisfaction report** as an administrator. Enter a question that people can answer on a five-point satisfaction scale, turn on invitations and save.
2. Submit a routed catalog request as an employee. Have the fulfillment desk claim the task, record the shared outcome and complete it. Eligible direct requests also issue an invitation when their native request state reaches `complete`. Outstanding approvals and fulfillment rules still apply.
3. Open **View your satisfaction survey** on the fulfillment receipt, or open **My request surveys** from **My requests**. The portal shows the pending count. Each invitation links to its source request by number.
4. Choose a rating from 1 to 5 and optionally write up to 1,000 characters, or decline. The receipt records the decision. The response is attributable. A colleague fulfilling the work has no access to the employee’s survey by virtue of that assignment.
5. Return to **Request satisfaction report** as an administrator. Select the edition to see its original question, eligible invitations, counts by status, response rate, mean, rating distribution and paged responses. Answers divided by pending, answered and declined invitations give the response rate. Withdrawals are excluded. A missing denominator is displayed explicitly.

## Hand the survey to a quality team

1. As an administrator, open **Request satisfaction report**, choose a staff group under **Survey managers** and save. Active staff members of that group (agents or administrators) now see **Request satisfaction report** on **My requests**. Requester accounts in the group do not.
2. As a survey manager, add up to 9 further questions after the rating. Each one is a **Rating from 1 to 5**, **Yes or no** or **Written answer**, and can be required. A blank row adds a question; clearing a question's text removes it. Every save that changes something creates a new edition, so invitations already issued keep the questions they were sent with.
3. Set **Sampling probability (percent)** and **Repeat interval (days)**:
   - The probability is roughly the share of newly completed requests that get an invitation. The draw is fixed for each request and edition, so reopening and completing a request again does not draw again.
   - The repeat interval skips an employee who received an invitation within that many days. Withdrawn invitations do not count. Use 0 to survey every sampled request.
4. When the deployment sends email (`DELIVERY_ENABLED`), turn on **Email invitations to verified addresses**. Each new invitation is also emailed with a link to the survey (see [Email invitations](#email-invitations)).
5. Read the edition's results: the headline rating as before, then for each further question its answer count, the yes/no split or the mean rating, and the email delivery states. The answer list shows only requests the manager can open; the totals cover the whole edition.

Only an administrator can change the manager group. Removing someone from the group, deactivating their account or changing their role ends their access on their next request.

## Email invitations

- An invitation is emailed only when the employee's account is active, uses a verified address, has notifications turned on and needs no password change.
- The delivery worker rechecks the invitation just before sending. If the employee has already answered or declined, the request was reopened or deleted, or the employee can no longer see the request, the email is cancelled.
- A failed send is retried from the delivery queue with the same invitation and link, and only one email per invitation is ever queued. Unsent jobs expire after 14 days, matching the default survey duration in ServiceNow.
- The report shows one count per state: `Not emailed`, `pending`, `skipped` (no eligible address, the invitation was already answered, declined or withdrawn, or the request is hidden from the recipient), `queued`, `processing`, `delivered`, `failed`, `cancelled`, or `retained` once delivery-queue retention removed the job. An administrator can retry a `failed` job from the delivery queue.

## Delivery and access

Fresh and upgraded desks start with surveys off. Enabling a survey applies prospectively to eligible transitions. Only requests with a recorded intake owner receive an invitation. Disabling a survey stops new invitations. Existing invitations still accept a decision under their original edition. Changing the wording creates a new edition. Concurrent configuration changes use the edition shown when the form was opened.

When a permitted workflow reopens a completed request, the outstanding invitation is withdrawn. Completing the request again may issue a fresh invitation under the current policy. An earlier answer or decline is final for that request. Repeating the same decision returns the saved receipt. A different decision returns a conflict. Request deletion removes its surveys.

The inbox, count, receipt link and submission check the recipient, current record visibility, table access and permission to see request state. The report and settings require an active administrator, or a current staff member of the manager group, with access to the request table. Operational audit events record the decision and identifiers. The rating and free-text comment live in the survey record.

## Integration and operations

| Interface | Purpose |
| --- | --- |
| `GET /api/openservice/request-surveys?offset=0` | Read the signed-in recipient’s invitations, 25 at a time |
| `GET /api/openservice/request-surveys/{survey_id}` | Read an authorized invitation and its original question |
| `POST /api/openservice/request-surveys/{survey_id}` | Submit `{"operation":"answer","rating":4,"comments":"Delivered on time","answers":[true,null,"Call first"]}` or `{"operation":"decline"}`. `answers` lists the further questions in order, with `null` for a skipped optional one; it can be left out when none is required |
| `GET /api/openservice/request-survey-report?edition=1&offset=0` | Read a specific edition. Omitting the edition selects the latest |
| `POST /api/openservice/request-survey-report` | Save `{"edition":0,"enabled":true,"question":"How satisfied are you with delivery?"}` using the current edition. Optional: `questions` (up to 9 of `{"text","type":"rating"\|"yes_no"\|"text","mandatory"}`), `probability` (1 to 100), `repeat_days` (0 to 365), `email` (true or false) and `manager_group` (a group `sys_id`, or `""` for administrators only). A setting left out keeps its current value |

Validation failures return 400. Changing `manager_group` as a manager returns 403. Turning on `email` while the deployment does not send email returns 409.

Survey definitions and invitations travel in the standard database backup. Migration 115 introduces the two tables and their indexes. It preserves previous requests and creates no historical invitations. Migration 121 adds the further questions, sampling, email and manager-group settings. Existing editions become single-question, unsampled, in-app surveys run by administrators, and existing invitations keep working unchanged. The existing application container handles the transaction directly.

## Compatibility and open work

OS-REQ-SURVEY-01 covers an identified recipient, one satisfaction question, completed service requests and an in-app response channel. The comparison target was ServiceNow Brazil Patch 2 on 24 November 2026. The platform documentation covers more trigger conditions, survey definitions, administration roles and scorecards. A separate Store application version was unverified. [Transactional triggers](https://www.servicenow.com/docs/r/servicenow-platform/c_TriggerConditions.html) · [Taking a survey](https://www.servicenow.com/docs/r/servicenow-platform/t_TakeASurvey.html) · [Scorecards](https://www.servicenow.com/docs/r/servicenow-platform/t_ViewAScorecard.html)

OS-REQ-SURVEY-02 adds the sampled, multi-question, emailed survey run by a delegated group, compared on 1 December 2026 with Brazil Patch 2m: the survey owner and trigger probability (Brazil), and the repeat interval and question types (the Australia form pages; no Brazil copy was found). It covers three question types out of the vendor's fifteen, one request trigger, a group rather than the survey_admin and survey_creator roles, and no reminders, retakes, anonymity or public surveys. OS-REQ-SURVEY-03 tracks optional AI drafting with explicit employee confirmation and permission checks. Both require separate acceptance evidence. The runtime for this pass uses JDK 27 and Spring Boot 4.2.0. [Java GA announcement](https://docs.oracle.com/en-us/iaas/releasenotes/java-management/jdk-27-release-note.htm) · [Spring Boot requirements](https://docs.spring.io/spring-boot/system-requirements.html)

## Verification on 1 December 2026

| Checked tree | Java tests | Chromium journeys | Migration cases | Touched Java lines, branches, methods |
| --- | ---: | ---: | ---: | --- |
| OS-REQ-SURVEY-02 on `148d249` | 2,239 | 180 | 186 | 4,277/4,277, 3,708/3,708, 94/94 |

The 659 workflow cases ran on both SQLite and PostgreSQL. Whole-application JaCoCo counters were 25,507/25,507 executable lines, 19,597/19,597 branches and 1,940/1,940 methods. The JavaScript coverage check and all 35 operator-script tests passed. The touched files are `RequestSurveys`, `WebController`, `Migrations`, `EmailOnboarding`, `DeliveryWorker` and `SmtpDelivery`.

The Docker Compose walkthrough ran on PostgreSQL at schema 121, with a local SMTP sink:
- Before delegation, the team lead got 403. An administrator then named the group and turned on email.
- The lead added two questions with a 30-day repeat interval. The lead got 403 when changing the managers, and so did a staff member outside the group.
- The employee's first email failed while the sink was down. After an application restart it was delivered on the third attempt, with the same survey link.
- A missing required answer returned 400 and a colleague got 404. The first answer returned 200, an identical resend returned 200, and a changed resend returned 409.
- A second completed request within 30 days issued no invitation. An invitation for an unverified address was marked skipped.
- The report showed 2 eligible invitations, 1 delivered email, 1 skipped and the correct per-question totals. After the lead left the group, the report returned 403.

The new manager acceptance test fails on the pre-feature code with 400 "Supply the current edition, enabled flag and rating question".

## Verification on 24 November 2026

| Checked tree | Java tests | Chromium journeys | Migration cases | Touched Java lines, branches, methods |
| --- | ---: | ---: | ---: | --- |
| Isolated change on `62d6aba` | 2,149 | 174 | 174 | 4,375/4,375, 3,645/3,645, 102/102 |
| Enterprise worktree including its 28 existing edits | 2,153 | 174 | 174 | 4,384/4,384, 3,655/3,655, 105/105 |

Chromium journeys and migration cases are included in the Java test totals. Whole-application JaCoCo counters for the isolated change were 24,742/24,742 executable lines, 18,895/18,895 branches and 1,859/1,859 methods. The enterprise worktree recorded 24,791/24,791 lines, 18,987/18,987 branches and 1,869/1,869 methods. The JavaScript coverage check and all 35 operator-script tests also passed on each tree.

The Docker Compose drill submitted a starter catalog order, completed its fulfillment task, denied a peer access to the invitation and changed the active question. The pending invitation retained its original wording through an application restart and a PostgreSQL restore into independent volumes. Two identical submissions produced one answer and one rating in the report. A separate restore drill upgraded schema 114 to 115.

QA checked field-level revocation, competing submissions, reopening, both survey decisions, paging past 25 responses and optional API comments. Chromium exercised keyboard navigation and the visible employee receipt in light desktop and dark mobile layouts. The focused HTTP regression returned 404 on the pre-feature revision.

Two existing browser journeys timed out in the concurrent combined run. The complete 174-case Chromium suite passed on repeat with the same source, assertions and timeouts.
