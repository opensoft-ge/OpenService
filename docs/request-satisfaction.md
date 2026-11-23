# Satisfaction surveys for fulfilled requests

A desk administrator can ask employees about the service they received. Each invitation belongs to the person who requested the work and keeps the wording in effect when the desk completed it. The administrator can see responses alongside request numbers.

## Run a desk survey

1. Open **My requests → Request satisfaction report** as an administrator. Enter a question that people can answer on a five-point satisfaction scale, turn on invitations and save.
2. Submit a routed catalog request as an employee. Have the fulfillment desk claim the task, record the shared outcome and complete it. Eligible direct requests also issue an invitation when their native request state reaches `complete`. Outstanding approvals and fulfillment rules still apply.
3. Open **View your satisfaction survey** on the fulfillment receipt, or open **My request surveys** from **My requests**. The portal shows the pending count. Each invitation links to its source request by number.
4. Choose a rating from 1 to 5 and optionally write up to 1,000 characters, or decline. The receipt records the decision. The response is attributable. A colleague fulfilling the work has no access to the employee’s survey by virtue of that assignment.
5. Return to **Request satisfaction report** as an administrator. Select the edition to see its original question, eligible invitations, counts by status, response rate, mean, rating distribution and paged responses. Answers divided by pending, answered and declined invitations give the response rate. Withdrawals are excluded. A missing denominator is displayed explicitly.

## Delivery and access

Fresh and upgraded desks start with surveys off. Enabling a survey applies prospectively to eligible transitions. Only requests with a recorded intake owner receive an invitation. Disabling a survey stops new invitations. Existing invitations still accept a decision under their original edition. Changing the wording creates a new edition. Concurrent configuration changes use the edition shown when the form was opened.

When a permitted workflow reopens a completed request, the outstanding invitation is withdrawn. Completing the request again may issue a fresh invitation under the current policy. An earlier answer or decline is final for that request. Repeating the same decision returns the saved receipt. A different decision returns a conflict. Request deletion removes its surveys through the database relationship.

The inbox, count, receipt link and submission check the recipient, current record visibility, table access and permission to see request state. The administrative report requires an active administrator with access to the request table. Operational audit events record the decision and identifiers. The rating and free-text comment live in the survey record.

## Integration and operations

| Interface | Purpose |
| --- | --- |
| `GET /api/openservice/request-surveys?offset=0` | Read the signed-in recipient’s invitations, 25 at a time |
| `GET /api/openservice/request-surveys/{survey_id}` | Read an authorized invitation and its original question |
| `POST /api/openservice/request-surveys/{survey_id}` | Submit `{"operation":"answer","rating":4,"comments":"Delivered on time"}` or `{"operation":"decline"}` |
| `GET /api/openservice/request-survey-report?edition=1&offset=0` | Read a specific edition. Omitting the edition selects the latest |
| `POST /api/openservice/request-survey-report` | Save `{"edition":0,"enabled":true,"question":"How satisfied are you with delivery?"}` using the current edition |

Survey definitions and invitations travel in the standard database backup. Migration 115 introduces the two tables and their indexes. It preserves previous requests and creates no historical invitations. The existing application container handles the transaction directly.

## Compatibility and open work

OS-REQ-SURVEY-01 covers an identified recipient, one satisfaction question, completed service requests and an in-app response channel. The comparison target was ServiceNow Brazil Patch 2 on 24 November 2026. The platform documentation covers more trigger conditions, survey definitions, administration roles and scorecards. A separate Store application version was unverified. [Transactional triggers](https://www.servicenow.com/docs/r/servicenow-platform/c_TriggerConditions.html) · [Taking a survey](https://www.servicenow.com/docs/r/servicenow-platform/t_TakeASurvey.html) · [Scorecards](https://www.servicenow.com/docs/r/servicenow-platform/t_ViewAScorecard.html)

OS-REQ-SURVEY-02 remains open for configurable sampling, email delivery, delegated survey managers and multi-question definitions. OS-REQ-SURVEY-03 tracks optional AI drafting with explicit employee confirmation and permission checks. Both require separate acceptance evidence. The runtime for this pass uses JDK 27 and Spring Boot 4.2.0. [Java GA announcement](https://docs.oracle.com/en-us/iaas/releasenotes/java-management/jdk-27-release-note.htm) · [Spring Boot requirements](https://docs.spring.io/spring-boot/system-requirements.html)

## Verification on 24 November 2026

| Checked tree | Java tests | Chromium journeys | Migration cases | Touched Java lines, branches, methods |
| --- | ---: | ---: | ---: | --- |
| Isolated change on `62d6aba` | 2,149 | 174 | 174 | 4,375/4,375, 3,645/3,645, 102/102 |
| Enterprise worktree including its 28 existing edits | 2,153 | 174 | 174 | 4,384/4,384, 3,655/3,655, 105/105 |

Chromium journeys and migration cases are included in the Java test totals. Whole-application JaCoCo counters for the isolated change were 24,742/24,742 executable lines, 18,895/18,895 branches and 1,859/1,859 methods. The enterprise worktree recorded 24,791/24,791 lines, 18,987/18,987 branches and 1,869/1,869 methods. The JavaScript coverage check and all 35 operator-script tests also passed on each tree.

The Docker Compose drill submitted a starter catalog order, completed its fulfillment task, denied a peer access to the invitation and changed the active question. The pending invitation retained its original wording through an application restart and a PostgreSQL restore into independent volumes. Two identical submissions produced one answer and one rating in the report. A separate restore drill upgraded schema 114 to 115.

QA checked field-level revocation, competing submissions, reopening, both survey decisions, paging past 25 responses and optional API comments. Chromium exercised keyboard navigation and the visible employee receipt in light desktop and dark mobile layouts. The focused HTTP regression returned 404 on the pre-feature revision.

Two existing browser journeys timed out in the concurrent combined run. The complete 174-case Chromium suite passed on repeat with the same source, assertions and timeouts.
