# Stakeholder briefings during a major incident

A commander can schedule an update for the network desk and a separate update for regional support. Each audience receives its own message in OpenService. The sent history records the author, the exact text, and the outcome for each intended recipient.

## Run a briefing

1. Open **Major incidents**, choose a declared outage, and go to **Stakeholder briefings**. The incident commander or an administrator with incident update permission can manage the schedule.
2. Enter a title, up to 20 distinct staff usernames, and the minutes until the first update is due. Use a repeat interval of zero for a single update. The workbench shows the due time in UTC.
3. Set `WORK_ENABLED=true` in the installation's private Compose `.env` and recreate the app to enable reminders. At the deadline the background worker sends the current commander one generic inbox reminder. The workbench also shows the deadline when the worker is offline. A restarted worker catches up. A command handoff redirects outstanding reminders.
4. Compose the update and choose **Send briefing**. The workbench records each recipient as delivered, disabled, or unavailable. Delivered means the recipient has an OpenService inbox notice. Opening the message is a separate user action. Open **Notifications → Review related work** as that person to read the briefing.
5. A recurring task becomes due again after its interval, measured from the actual send. Staff may send early. Snooze changes the next deadline. Cancel stops that schedule. Restoring service or demoting the incident stops pending briefings. Reopening the incident requires the commander to choose a new schedule.

The commander and authorized administrators can review the full delivery list. Other staff see only editions delivered to their own account and only while they can read the incident. The inbox stores a generic message. The link checks current access each time it opens. The workbench shows the most recent 100 visible editions. Schedule and delivery history survive application restarts.

## HTTP and operator checks

Use the existing `GET` and `POST /api/openservice/incidents/{id}/major` endpoints. Commands require the current `revision` and `record_revision` from the workbench response. A stale command returns HTTP 409. The briefing, delivery outcomes, notices, and next schedule commit in the same transaction.

| Operation | Additional fields | Result |
| --- | --- | --- |
| `schedule` | `title`, `recipients` (comma- or newline-separated usernames), `due_minutes`, `repeat_minutes` | Creates an audience and schedule. Each interval is 0–10,080 minutes. |
| `send` | `briefing_id`, `message` | Records one edition and the delivery outcome for every recipient. |
| `snooze` | `briefing_id`, `due_minutes` | Moves the next deadline by 1–10,080 minutes. |
| `cancel` | `briefing_id` | Stops an active schedule and retains earlier editions. |

Migration 107 adds briefing schedules, recipients, editions and delivery outcomes. Existing incidents start with no scheduled briefings. Manual staff publications and post-incident reports continue to use their existing records.

## Compatibility scope

The 22 November 2026 review covers ServiceNow Brazil Major Incident Management in Service Operations Workspace and Task Communications Management. ServiceNow describes due and overdue tasks, recurring updates, snoozing, recipient management, and composing a communication. OpenService implements that workflow for named internal staff through the native inbox. Groups, reusable plan definitions, email, SMS, portal-wide announcements, and assisted composition remain separate capabilities. Exact installed ServiceNow Store application versions and tenant-level interoperability were unverified. [Workbench](https://www.servicenow.com/docs/r/it-service-management/service-operations-workspace/communicating-with-stakeholders-sow.html) · [Recipient management](https://www.servicenow.com/docs/r/it-service-management/service-operations-workspace/manage-recipients-mim-sow.html) · [Composition](https://www.servicenow.com/docs/r/it-service-management/service-operations-workspace/compose-communication-mim-sow.html) · [Communication task definitions](https://www.servicenow.com/docs/r/servicenow-platform/task-communications-management/create-comm-task-definition.html)

The reference family was Brazil with Patch 2 GA confirmed. This pass kept Java 27 and Spring Boot 4.2.0. [ServiceNow family release](https://www.servicenow.com/community/upgrades-and-patching-blogs/brazil-patch-2-ga-family-release-now-available/ba-p/3618406) · [Oracle Java 27 release](https://docs.oracle.com/en-us/iaas/releasenotes/java-management/jdk-27-release-note.htm) · [Spring Boot requirements](https://docs.spring.io/spring-boot/system-requirements.html)


## Verification

The HTTP acceptance test runs against SQLite and PostgreSQL and submits the same send from two clients concurrently. It checks that one client succeeds, the other gets 409, and only one edition and one eligible recipient notice exist. It also covers notifications disabled, deactivated accounts, changed incident visibility, cross-incident task IDs, commander handoff, snooze, cancellation and restoration. Before implementation the schedule command returned HTTP 400.

Chromium drives the commander form and a separate recipient session, opens the inbox link and checks the recipient view. The workbench also passes the project's accessibility scan in light desktop and dark mobile layouts. The migration suite starts from an existing declaration and verifies one reminder after two restarts on each database. A fresh Docker image and a separate in-place PostgreSQL upgrade from schema 106 to 107 exercised the real scheduled worker, app restart, duplicate send and stop after restoration.

Run the focused checks with Java 27 and Docker available.

```sh
./mvnw -B '-Dtest=WorkflowTest#stakeholderBriefings,PostgresWorkflowTest#stakeholderBriefings,BrowserTest#majorIncidentCommandJourney,MigrationsTest#existingDeclarationAcquiresBriefingsAfterUpgrade+majorIncidentUpgradeRetainsCommandAndChronology' test
```

The clean feature suite passed 2,109 distinct Java tests, including 166 Chromium tests and 158 migration cases. All 35 Python tests and the browser JavaScript coverage checks passed. The repository JaCoCo report covered 23,372/23,372 executable lines, 18,262/18,262 branches and 1,775/1,775 methods. For the five changed Java files the totals were 741/741 lines, 510/510 branches and 29/29 methods.
