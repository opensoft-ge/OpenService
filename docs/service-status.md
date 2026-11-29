# Employee service status

Employees can check whether a service is affected before they report a problem. They can also follow a service to hear when an outage starts, ends or is withdrawn. The status comes from the outages recorded on configuration items: those desk staff record, those opened automatically by service monitoring episodes and ended when staff review recovery after every monitor reports up, and those opened and closed automatically by network circuit interruptions. An administrator decides which items appear on the status page and under what name.

## Publish a service

1. An administrator opens the configuration item, then **Outages and recorded availability**.
2. Under **Employee status page**, enter the name employees should see, for example `Payroll`.
3. Choose whether the service is shown and whether outage summaries are shown to employees, then save.

Employees never see the configuration item record, its observed evidence or its staff history. They see the published name, the current status, the last 90 days and planned maintenance. They see the outage summary only when the administrator chose **Shown to employees** for outage summaries. Agents can see the settings and the number of followers but cannot change them. At most 250 services can be published at once.

## Check status

Every signed-in account, including requesters and readers, can open **Service status** from the navigation:

- **Current status** lists every ongoing entry on a published service: an outage, a degradation or maintenance in progress. An entry is ongoing once it has begun and until its end, or indefinitely if it has no end.
- **Planned maintenance in the next five days** lists maintenance that has not started yet.
- **Services** lists each published service with its worst current status and whether you follow it.

The service page shows one mark per UTC day for the last 90 days, each showing the most severe status that day: No issues (a short bar), Planned maintenance (a dashed outline), Service degradation (a striped bar) or Outage (a full solid bar). The legend repeats these shapes. Days with an entry are in the Tab order and show their date and status when focused. Below the marks are every ongoing entry, the 100 latest-starting entries that ended within the 90 days and the next 100 scheduled maintenance entries, not only the next five days. The report form under **Report a problem** lists current issues so an employee can see that the desk already knows.

## Follow a service

On a service page, **Follow** marks the service **Following** in the board's **Services** list (`following: true` in the API); **Stop following** clears it. Following is personal, takes effect at once and can be repeated safely. A follower receives an inbox notification, linked back to the service page, when staff, a monitor episode (an outage) or a circuit interruption (an outage and its end):

- record an outage, degradation or maintenance that has not already ended (`Payroll: Outage since 2026-11-28T09:00:00Z.` or `Payroll: Planned maintenance scheduled from … until ….`);
- record its end (`Payroll: Outage ended at ….`), including when staff review a monitor episode's recovery;
- withdraw an entry that had not ended (`Payroll: Outage entry withdrawn.`).

An automated outage carries a generated summary (the title of the monitored resource in the service map, or `Circuit interruption at` and the network port's title), shown to employees only when outage summaries are shown.

Notices follow the account's notification preference and are not sent to deactivated accounts or accounts awaiting a password change. Recording or withdrawing an entry that ended in the past changes the history but sends nothing. A duplicate staff submission with the same request identity is recognized and sends nothing new. When a service is unpublished, its page and earlier notification links return 404 and no further notices are sent; followers are kept in case it is published again. Deleting the configuration item removes its status settings and followers.

## HTTP contract

| Method and path | Who | Behaviour |
|---|---|---|
| `GET /api/openservice/service-status` | Any signed-in account | `current`, `planned` and `services` (`record_id`, `label`, `status`, `status_label`, `following`), plus `now`. |
| `GET /api/openservice/service-status/{id}` | Any signed-in account | `record_id`, `label`, `status`, `status_label`, `days` (90 entries of `date`, `status`, `label`), `entries` newest first (every ongoing entry, up to 100 that ended within the 90 days and the next 100 that have not begun), `following` and `now`. 404 when the service is not published. |
| `POST /api/openservice/service-status/{id}` | Any signed-in account | Body exactly `{"following": true\|false}`; returns the service page. 400 for any other body, 404 when not published. |
| `POST /api/openservice/configuration-items/{id}/status-page` | Administrator | Body exactly `revision`, `label` (1 to 80 characters), `details` and `published` (booleans). Returns the settings with `followers`. 403 for others, 404 for an unknown item, 409 for a stale revision, 400 beyond 250 published services. |

Entries carry `record_id` (the published service id), `service` (its published label), `kind` (`outage`, `degradation`, `planned`), `kind_label`, `status` (`scheduled`, `ongoing`, `ended`), `begin`, `end` (empty while open) and `message` (empty unless summaries are shown). The staff outage page also returns `status_page` and `can_publish`. Notification context for these notices resolves to `/service-status/{id}`. Migration 119 adds `os_status_service` and `os_status_subscription`; existing outages stay staff-only until a service is published.

## Compatibility scope

The 28 November 2026 review covered the ServiceNow Brazil Service Portal service status widgets: Business Service Status, Current Status, Planned Maintenance, Service History, Service Status, the legend and Service Status Subscription. Brazil shows services from `cmdb_ci_service`. It treats an outage as ongoing when its end is empty or later than now, lists planned maintenance in the next five days, shows three months of daily status and lets users subscribe. OpenService has no separate business service class, so an administrator publishes selected configuration items instead. The four status labels follow the Brazil legend, and the optional outage summary mirrors the Current Status widget's **Show outage details** option.

Brazil does not document which events notify a subscriber, by which channel, or how unsubscribing works; the official subscription page lists no options. The begin, end and withdrawal notices above are a local design informed by community descriptions, not verified vendor behaviour. Not covered: email or SMS delivery of status updates, service offerings and child offerings inherited from a business service, status computed directly from monitoring health (monitor episodes and circuit interruptions appear only through the outages they record), the Desktop Assistant outage view and Service Portal widget configuration. [Service status widgets](https://www.servicenow.com/docs/r/platform-user-interface/service-portal/service-status-widgets.html) · [Current Status](https://www.servicenow.com/docs/r/platform-user-interface/service-portal/current-status-widget.html) · [Planned Maintenance](https://www.servicenow.com/docs/r/platform-user-interface/service-portal/planned-maintenance-widget.html) · [Service Status Subscription](https://www.servicenow.com/docs/r/platform-user-interface/service-portal/service-status-subscription.html)

The reference family was Brazil with Patch 2 (W46 hotfix listed on 12 November 2026). This pass kept Java 27 and Spring Boot 4.2.0.

## Verification

Before this change `GET /api/openservice/service-status` returned 404 and outages were visible to staff only.

Self-hosted Docker walkthrough (PostgreSQL, schema 119) with an administrator, an agent and two requesters:

- Before publishing, the employee board listed 0 services and the service page returned 404. An agent's publish attempt returned 403.
- The administrator published `Payroll` (revision 1). The first employee followed it; the second did not.
- An agent recorded an outage. Only the follower received `Payroll: Outage since 2026-11-28T11:55:28.680Z.`; a duplicate submission with the same request identity returned the same outage and still one notice.
- The board showed the outage with its summary and the report form listed the issue with its start; the staff evidence never appeared in employee pages.
- After an application restart the status was still Outage.
- Recording the end sent `Payroll: Outage ended at 2026-11-28T12:00:31.283Z.`; the status returned to No issues while today's mark stayed Outage and the entry showed ended.
- After unpublishing, the service page and the earlier notification link returned 404 and the board listed 0 services; the follower row was kept.

Automated evidence: `ServiceStatusAcceptance` (journey, the 250-service limit, the admin panel disclosure in `serviceStatusDisclosure`, ongoing entries beyond 100 scheduled maintenance entries in `serviceStatusOngoingBeyondScheduledLimit`, ongoing entries beyond 100 newer entries in `serviceStatusOngoingBeyondRecentLimit`, the next 100 scheduled entries in `serviceStatusNextScheduledLimit` and the 100 latest-starting ended entries in `serviceStatusEndedLimit`) runs on SQLite and PostgreSQL, `ServiceStatusBrowserAcceptance` covers the keyboard follow journey with axe in light, dark and mobile layouts (`BrowserTest#serviceStatusFollowJourney`) and day marks that differ by shape, not only colour, with days that have entries reachable by keyboard (`BrowserTest#serviceStatusDayMarksWithoutColour`), and `MigrationsTest#serviceStatusUpgradeKeepsOutagesPrivateUntilPublished` checks the upgrade. Focused run:

```
./mvnw -B '-Dtest=WorkflowTest#serviceStatus*,PostgresWorkflowTest#serviceStatus*,BrowserTest#serviceStatus*,MigrationsTest#serviceStatusUpgradeKeepsOutagesPrivateUntilPublished' test
```

`sh scripts/verify.sh` passed: 2190 tests with 0 failures, errors or skips; repository JaCoCo line 25089/25089, branch 19174/19174, method 1895/1895. Touched files: `ServiceStatus` 93/93 lines, 71/71 branches, 12/12 methods; `ServiceOutages` 11/11, 106/106, 9/9; `Migrations` 552/552, 268/268, 3/3; `Service` 590/590, 308/308, 39/39; `NoticeTargets` 26/26, 22/22, 3/3; `WebController` 3143/3143, 3051/3051, 46/46.
