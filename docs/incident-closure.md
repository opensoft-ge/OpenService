# Incident resolution and automatic closure

Employees can review a fix while an ordinary incident is resolved. A self-hosted desk can set a response window and let its background worker close incidents that remain resolved. If the problem returns after closure, its reporter can open a linked incident and track the new work separately. Staff continue to close major incidents through incident command.

## Run the workflow

1. An administrator opens **Incidents → Incident closure policy**. Set a window of 1–90 days. Choose whether it starts at resolution or the most recent record edit, public reply or internal journal note. Choose calendar days or Monday through Friday. Both preserve the original UTC time of day. Set `WORK_ENABLED=true` in the private Docker Compose environment on a worker instance and recreate that application container.
2. The employee uses **Report a problem**. The desk starts work, opens **Related incidents**, enters a public resolution and chooses **Resolve and share update**. The original receipt shows the fix and its closure deadline. Internal journal text stays in the desk. On a related incident that also becomes resolved, the same policy schedules a separate deadline.
3. The reporter can confirm closure or reopen before the worker closes the report. Reopening cancels the timer. Another resolution starts a fresh window. A replayed public reply keeps its original effect. For activity-based windows, a new reply can extend the deadline.
4. With no further action, the worker attempts the native closure transition. It records the deadline, policy revision and authorizing administrator on the incident. Pending approvals, required tasks, current permissions and the configured transition still apply. A blocked incident appears in **Pending closures** and becomes eligible for another attempt one hour later. The worker processes up to 25 due incidents per poll.
5. If the problem recurs, open the closed receipt and choose **Create follow-up report**. Supply a fresh summary and symptoms. The starter desk routes the new incident. Each receipt links to its counterpart when the viewer still has access. Repeating the same submission returns the same new incident. A different submission against an already-linked original returns a conflict.

## Policy changes and recovery

Automatic closure is off on new and upgraded installations. Enabling it applies to subsequent transitions into Resolved. Existing resolved incidents retain their state. A pending incident keeps the window length, counting convention and clock basis it received at resolution. Saving zero days cancels all pending closures.

Saving the rule authorizes the worker under the saving administrator's current account. Disabling that account, changing its role or invalidating its authentication revision pauses execution. An active administrator can review and save the policy to resume it. Restarting OpenService or restoring a PostgreSQL backup preserves the deadlines. The worker checks the current incident state and role again when processing a due timer.

The administrator API supports `GET` and `POST /api/openservice/incident-closure`. To save a rule, send the returned `revision`, integer `days`, `basis` of `resolution` or `activity`, and `calendar` of `calendar` or `weekdays`. The response includes the next 100 pending records, any blocking reason and this instance's worker setting. A stale policy revision returns HTTP 409. An employee can submit `operation=followup`, the original `revision`, `short_description` and `description` to `POST /api/openservice/reported-incidents/{id}`. The response contains the new incident receipt.

## Compatibility and evidence

This implementation covers the ordinary-incident resolution window, administrator attribution, an employee decision and a linked portal follow-up. ServiceNow also documents inbound resolution-email handling and configurable fields to copy. OpenService collects a fresh report in the portal, or by an [emailed "Please reopen" reply](incident-email.md). Configurable copied fields remain open. Its weekday clock counts Monday through Friday in UTC. Holiday calendars and local business schedules remain open. The desk can separately [request information from a caller](caller-information.md) before resolution. [Configure incident auto-closure](https://www.servicenow.com/docs/r/it-service-management/incident-management/configure-incident-auto-close.html) · [Reopen an incident](https://www.servicenow.com/docs/r/it-service-management/incident-management/reopening-incident.html) · [Incident management properties](https://www.servicenow.com/docs/r/it-service-management/incident-management/incident-management-properties.html)

The repeatable focused check is `./mvnw -Dtest=WorkflowTest#incidentResolutionWindow,PostgresWorkflowTest#incidentResolutionWindow,BrowserTest#incidentResolutionWindow,MigrationsTest#incidentResolutionUpgradeIsProspective test`. Install the browser check dependencies with `npm ci --prefix tools/browser-coverage`. The HTTP tests exercise concurrent worker polls and follow-up requests, restricted receipts, revoked policy authority and recovery after a blocked transition. The Chromium journey covers admin setup, desk resolution and a mobile employee follow-up. The migration tests start with an already-resolved incident on both database backends.

## Docker verification on 23 November 2026

On a disposable Compose installation, an employee rejected a first resolution, reviewed a second resolution and kept the same deadline through an application restart and a PostgreSQL dump restored to a separate installation. After the test advanced that disposable deadline, the scheduled worker wrote one closure event. Two follow-up submissions returned the same new receipt.

A second run made 28 incidents due on a two-replica installation. One had an outstanding required recovery task. The workers closed the other 27, reported the blocked incident and closed it after staff completed the task and the test advanced its retry time. The database contained 28 distinct incident closure events. A separate upgrade and restore drill migrated schema 110 to 111 while preserving prior records, configuration, account credentials and attachment data.

A third Compose run demoted the administrator who authorized closure, then restored that account's administrator role. The overdue incident stayed resolved. A different administrator saved the policy, after which the worker closed the incident and attributed the audit entry to the new authorizer.

## Regression coverage

The complete feature-branch run passed 2,129 distinct Java tests, including 170 Chromium journeys and 166 migration cases. Across the five changed production Java files, JaCoCo covered 4,404 of 4,404 executable lines, 3,621 of 3,621 branches and 105 of 105 methods. The closure service itself covered 167 of 167 lines, 64 of 64 branches and 14 of 14 methods. The application totals were 24,088 lines, 18,588 branches and 1,819 methods, with zero misses.

The same run with the enterprise worktree's existing QA changes passed 2,133 distinct Java tests. Its application totals were 24,137 lines, 18,680 branches and 1,829 methods, with zero misses. Both runs passed the JavaScript coverage gate and the repository's Python operator checks. The Chromium suite also exercised the new pages with accessibility checks in light and dark themes.
