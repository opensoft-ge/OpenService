# An incident awaiting the caller

When an employee reports a problem, a desk agent can ask for missing information and put the incident on hold. The employee can answer from their phone. The incident resumes under the same number, with the earlier discussion intact. An unanswered report can proceed to resolution after the final wait.

## Run the handoff

1. Enable the starter desk or configure a support group for employee incident intake. To run scheduled reminders, set `WORK_ENABLED=true` in the private Compose `.env` on a worker instance and recreate that service with `docker compose up -d app`. The desk page shows whether the local instance runs the worker. Employee replies can resume work immediately.
2. As an employee, open **Report a problem**, describe the outage, and submit it. As a desk agent, start work on the incident. Open **Related incidents** and select **Ask caller and put on hold** after entering the public question, total inbox requests (1–5) and weekdays between checks (1–30). The defaults are three requests and one weekday. The first notice counts toward the total.
3. As the reporter, open **Notifications**, select **Review related work**, and answer under **Public replies**. When the reporter can post a public reply, the receipt shows how many requests have been sent and the next check in UTC. A new reply resumes work. A replay of an earlier reply, a desk comment, or another employee's activity cannot consume the question. The current assignee receives the reply notification if their account, access and notification preference permit it. If the initiating agent sees no assignee, the reply notification goes to that agent.
4. Leave a second incident unanswered. Each due check sends at most one new reminder, with a fresh wait even after worker downtime. At the final deadline the worker uses the incident's normal resolution transition and records the reason in the public journal. The employee can review, reopen, or accept the resolution. An independently enabled [closure policy](incident-closure.md) can subsequently close the incident.

## Operate and recover

Only standalone ordinary incidents with an eligible, opted-in reporter and an explicit desk question enter this process. On desks that configure the routing group as a typed reference, employee intake also requires the reporter to be able to reference that group. Upgrading preserves every existing manual hold. Business days are Monday through Friday in UTC. The saved schedule, sent count, reply flag and initiating account survive a restart or database restore. Generic inbox messages carry an access-checked link. Case details and the question stay on the incident receipt.

The worker rechecks the initiating agent's authorization, the incident and field permissions, reporter eligibility and the configured transition. A blocked plan displays a desk-review message and retries after an hour. A recorded caller answer remains pending until the return to work succeeds. If the original agent has lost their grant, an authorized agent can review the public reply and move the incident manually. Changing its state or replacing its hold reason cancels that reminder schedule. The audit records each request, reminder and outcome under the initiating staff account.

The Brazil release also describes inbound email replies, a distinct resolution code and configurable instance properties. OpenService uses an authenticated portal reply, a public resolution note and a per-incident schedule. Employees can also [answer by email](incident-email.md). Tenant holiday calendars and answering through a conversational channel remain open. Incident Management retains its existing 0.75 product-area score. [ServiceNow incident release notes](https://www.servicenow.com/docs/r/release-notes/incident-management-rn.html) · [Incident properties](https://www.servicenow.com/docs/r/it-service-management/incident-management/incident-management-properties.html) · [Actionable ITSM notifications](https://www.servicenow.com/docs/r/it-service-management/itsm-virtual-agent/itsm-actionable-notification-flows.html)

## Repeat the checks

Install the browser dependencies with `npm ci --prefix tools/browser-coverage`, then run the focused journeys with the repository JDK and Docker available.

```sh
./mvnw -Dtest=WorkflowTest#callerInformationJourney,PostgresWorkflowTest#callerInformationJourney,BrowserTest#callerInformationHandoff,MigrationsTest#callerReminderUpgradePreservesManualHolds test
```

The HTTP journey covers both database engines, simultaneous worker polls, reassignment, opt-out, revoked authority, stale plans and repeat submissions. The Chromium journey follows the notification links as a desktop operator and a mobile employee in both themes. Upgrade tests start with an ordinary incident already on hold.

## Qualification on 23 November 2026

The product change passed 2,134 Java tests with zero failures or skips across fresh Maven test shards and the aggregate verification gate, including 171 Chromium cases and 168 migration cases. Across all nine changed production classes, JaCoCo covered 4,759/4,759 executable lines, 3,833/3,833 branches and 132/132 methods. The new caller service covered 158/158 lines, 40/40 branches and 9/9 methods. The integrated enterprise worktree passed 2,138 distinct Java tests, including its existing local QA changes. Both configurations passed the browser JavaScript coverage gate and all 35 Python operator checks. An earlier unsharded run hit a local socket allocation failure in its final five PostgreSQL cases. Those cases were replayed separately before the full rerun.

On Docker Compose with PostgreSQL, two submissions of the same answer produced one journal entry and one return to work. The pending schedule for a second incident survived an app restart and an independent restore. After the drill advanced the deadlines in the restored database, the worker recorded one reminder, one resolution and one subsequent policy closure. A separate run reassigned the incident and confirmed that only the new assignee could open the desk notice. An unfinished required task blocked resolution until it was completed. The previous image upgraded from schema 111 to 112 in the restore drill.
