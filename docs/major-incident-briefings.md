# Stakeholder briefings during a major incident

A commander can schedule an update for the network desk and a separate update for regional support. Each audience receives its own message in OpenService and, when the commander chooses, by email. The sent history records the author, the exact text, and the inbox and email outcome for each intended recipient. A recipient whose email failed can be sent that edition again without repeating it to anyone else.

## Run a briefing

1. Open **Major incidents**, choose a declared outage, and go to **Stakeholder briefings**. The incident commander or an administrator with incident update permission can manage the schedule.
2. Enter a title, up to 20 distinct staff usernames, and the minutes until the first update is due. Use a repeat interval of zero for a single update. The workbench shows the due time in UTC. The API marks a schedule due only while it is active.
3. Set `WORK_ENABLED=true` in the installation's private Compose `.env` and recreate the app to enable reminders. At the deadline the background worker sends the current commander one generic inbox reminder. The workbench also shows the deadline when the worker is offline. A restarted worker catches up. A command handoff redirects outstanding reminders.
4. Compose the update and choose **Send briefing**. The workbench records each recipient as delivered, disabled, or unavailable. Delivered means the recipient has an OpenService inbox notice. Opening the message is a separate user action. Open **Notifications → Review related work** as that person to read the briefing.
5. To reach people outside the inbox, select **Also email each update to recipients with a verified address** when scheduling. See [Email a briefing](#email-a-briefing).
6. A recurring task becomes due again after its interval, measured from the actual send. Staff may send early. Snooze changes the next deadline. Cancel stops that schedule. Restoring service or demoting the incident stops pending briefings. Reopening the incident requires the commander to choose a new schedule.

The commander and authorized administrators can review the full delivery list. Other staff see only editions delivered to their own account and only while they can read the incident. The inbox stores a generic message. The link checks current access each time it opens. The workbench shows the most recent 100 visible editions. Schedule and delivery history survive application restarts.

## Email a briefing

Configure outbound SMTP (`DELIVERY_ENABLED=true`) and `PUBLIC_BASE_URL` as described in the [self-hosting guide](self-hosting.md). Without delivery enabled, a schedule that asks for email is refused with HTTP 409 "Email delivery is not enabled"; inbox-only schedules still work. An emailed schedule sends each edition to every recipient who also received the inbox notice. The email carries the briefing text, the incident number and title in the subject, and a link back to **Stakeholder briefings**. It goes only to a staff account that is active, has a verified address and has notifications on. Recipients never see each other's addresses or delivery status.

The delivery worker queues the email and checks again immediately before transport. If the account was deactivated, its address changed, notifications were turned off or the person lost access to the incident, the email is cancelled. SMTP failures retry with backoff and a stable `Message-ID`. After five refusals the email is marked failed.

The commander sees one email state per recipient:

| State | Meaning |
| --- | --- |
| Waiting for the delivery worker | Recorded with the edition; not yet queued. |
| Queued, sending | In the durable delivery queue. |
| Accepted by the mail server | SMTP accepted it. Reading it is a separate action. |
| Failed | Every retry was refused. |
| Cancelled before sending | Eligibility changed before transport. |
| Not sent | Not delivered to the inbox, or no verified address, notifications off or no incident access when it was queued. |
| Removed by delivery retention | The queue record was purged under the retention policy. |

For a failed, cancelled or not-sent email whose inbox notice was delivered, choose **Email again**. An edition that never reached the recipient's inbox is not offered again. Only that recipient receives the edition again, after the same checks. A failed job that is still in the administrator's **Delivery queue** is marked `SUPERSEDED` so it cannot be retried into a duplicate. Email again works while the outage is declared, like sending.

## HTTP and operator checks

Use the existing `GET` and `POST /api/openservice/incidents/{id}/major` endpoints. For each POST, take `revision` from `result.major.revision` in the latest GET and convert `result.incident.sys_mod_count` to an integer for `record_revision`. Send both as JSON numbers. For example, a GET with major revision `2` and incident modification count `"3"` supplies `"revision": 2, "record_revision": 3` for the next command. A stale command returns HTTP 409. The briefing, delivery outcomes, notices, and next schedule commit in the same transaction.

| Operation | Additional fields | Result |
| --- | --- | --- |
| `schedule` | `title`, `recipients` (comma- or newline-separated usernames), `due_minutes`, `repeat_minutes`, optional `email` (`true` or `false`, default `false`) | Creates an audience and schedule. Each interval is 0 to 10,080 minutes. `email: true` returns HTTP 409 unless email delivery is enabled. |
| `send` | `briefing_id`, `message` | Records one edition and the delivery outcome for every recipient. |
| `snooze` | `briefing_id`, `due_minutes` | Moves the next deadline by 1 to 10,080 minutes. |
| `cancel` | `briefing_id` | Stops an active schedule and retains earlier editions. |
| `resend` | `edition_id`, `user_id` | Emails one recipient again when that email was skipped, failed or cancelled and the inbox outcome is `delivered`. Otherwise, or when email delivery is not enabled, HTTP 409; an edition from another incident returns 404. |

Each `briefing_history[].delivery[]` entry for the commander includes `user_id`, `recipient`, `outcome` and `email`. `email` is empty for inbox-only schedules, otherwise one of `pending`, `queued`, `processing`, `delivered`, `failed`, `cancelled`, `skipped` or `retained`.

Migration 107 adds briefing schedules, recipients, editions and delivery outcomes. Migration 118 adds the email choice and per-recipient email state; earlier schedules stay inbox-only. Existing incidents start with no scheduled briefings. Manual staff publications and post-incident reports continue to use their existing records.

## Compatibility scope

The 22 November 2026 review covers ServiceNow Brazil Major Incident Management in Service Operations Workspace and Task Communications Management. ServiceNow describes due and overdue tasks, recurring updates, snoozing, recipient management, and composing a communication. OpenService implements that workflow for named internal staff through the native inbox. The 27 November pass adds the documented email channel for those named recipients. Groups, reusable plan definitions, Cc/Bcc and attachments, SMS, Teams, portal-wide announcements, and assisted composition remain separate capabilities. ServiceNow does not document per-recipient failure display or resend for communication tasks; that recovery is a local design. Exact installed ServiceNow Store application versions and tenant-level interoperability were unverified. [Workbench](https://www.servicenow.com/docs/r/it-service-management/service-operations-workspace/communicating-with-stakeholders-sow.html) · [Recipient management](https://www.servicenow.com/docs/r/it-service-management/service-operations-workspace/manage-recipients-mim-sow.html) · [Composition](https://www.servicenow.com/docs/r/it-service-management/service-operations-workspace/compose-communication-mim-sow.html) · [Communication task definitions](https://www.servicenow.com/docs/r/servicenow-platform/task-communications-management/create-comm-task-definition.html)

The reference family was Brazil with Patch 2 GA confirmed. This pass kept Java 27 and Spring Boot 4.2.0. [ServiceNow family release](https://www.servicenow.com/community/upgrades-and-patching-blogs/brazil-patch-2-ga-family-release-now-available/ba-p/3618406) · [Oracle Java 27 release](https://docs.oracle.com/en-us/iaas/releasenotes/java-management/jdk-27-release-note.htm) · [Spring Boot requirements](https://docs.spring.io/spring-boot/system-requirements.html)


## Verification

The HTTP acceptance test runs against SQLite and PostgreSQL and submits the same send from two clients concurrently. It checks that one client succeeds, the other gets 409, and only one edition and one eligible recipient notice exist. It also covers notifications disabled, deactivated accounts, changed incident visibility, cross-incident task IDs, commander handoff, snooze, cancellation and restoration. Before implementation the schedule command returned HTTP 400.

Chromium drives the commander form and a separate recipient session, opens the inbox link and checks the recipient view. The workbench also passes the project's accessibility scan in light desktop and dark mobile layouts. The migration suite starts from an existing declaration and verifies one reminder after two restarts on each database. A fresh Docker image and a separate in-place PostgreSQL upgrade from schema 106 to 107 exercised the real scheduled worker, app restart, duplicate send and stop after restoration.

Run the focused checks with Java 27 and Docker available.

```sh
./mvnw -B '-Dtest=WorkflowTest#stakeholderBriefings,PostgresWorkflowTest#stakeholderBriefings,BrowserTest#majorIncidentCommandJourney,MigrationsTest#existingDeclarationAcquiresBriefingsAfterUpgrade+majorIncidentUpgradeRetainsCommandAndChronology' test
```

The clean feature suite passed 2,109 distinct Java tests, including 166 Chromium tests and 158 migration cases. All 35 Python tests and the browser JavaScript coverage checks passed. The repository JaCoCo report covered 23,372/23,372 executable lines, 18,262/18,262 branches and 1,775/1,775 methods. For the five changed Java files the totals were 741/741 lines, 510/510 branches and 29/29 methods.

### Email (27 November 2026)

`BriefingMailAcceptance` runs against SQLite and PostgreSQL. It covers the following cases:

- An invalid channel value is rejected and an inbox-only schedule keeps working.
- Recipients who are skipped get no email: the account has notifications off, has no verified address or cannot see the incident.
- The subject, body and link are checked on each message the mail server accepts.
- Recipients cannot see anyone's delivery state.
- Resend checks authorization and the incident boundary.
- After five rejections a message is failed. A resend supersedes that job and it cannot be retried.
- A message is cancelled when the incident becomes private, the address changes, the account is deactivated or the payload is tampered with.
- A job removed by delivery retention is shown as retained, and resend stops once the incident is restored.
- A full outbox still sends jobs that are already queued.
- Overlapping delivery workers on PostgreSQL create one job and send one message.
- With delivery disabled, an emailed schedule is refused and the workbench hides the email option.
- Resend is refused for an edition the recipient's inbox never received, and when delivery is disabled, where the workbench hides "Email again".

Chromium drives the commander's flow by keyboard: schedule with email, send, see the failure, then "Email again". The accessibility scan passes in light desktop and dark mobile layouts. `MigrationsTest#briefingUpgradeKeepsEarlierSchedulesInboxOnly` upgrades schema 117 to 118 on both databases and checks that earlier plans stay inbox-only.

The self-hosted Docker walkthrough used a fresh image on PostgreSQL with an SMTP sink. It ran at schema 118, and the app was restarted while two emails were queued. The results:

- The operations recipient's email was delivered.
- The executive's email failed after five refusals.
- A bystander's resend got 403 and a resend of a delivered email got 409.
- Once the sink accepted mail, a resend to the executive was delivered.
- The sink held exactly two messages, and the outbox showed delivered, superseded and delivered jobs.

```sh
./mvnw -B '-Dtest=WorkflowTest#briefingEmail*,PostgresWorkflowTest#briefingEmail*,BrowserTest#briefingEmailResend,MigrationsTest#briefingUpgradeKeepsEarlierSchedulesInboxOnly' test
```

On 28 November 2026 the clean suite passed all 2,183 Java tests with none skipped. That included 176 Chromium tests and 180 migration cases. All 35 Python tests and the browser JavaScript coverage checks passed. The repository JaCoCo report covered 24,964/24,964 lines, 19,075/19,075 branches and 1,883/1,883 methods. For the seven Java files the feature changed (MajorBriefings, MajorIncidents, DeliveryWorker, EmailOnboarding, SmtpDelivery, Migrations and Store) the totals were 1,012/1,012 lines, 655/655 branches and 50/50 methods.
