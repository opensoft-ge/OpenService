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

## Service offerings

A published service can have offerings: narrower services employees recognise, such as **Mail web** and **Mail mobile** under **Mail**. An outage on the service then reaches the people who follow only an offering.

1. The administrator opens the offering's configuration item, then **Outages and recorded availability**, and chooses the parent under **Offering of**. The list shows published services that are not offerings themselves, so offerings sit one level under their service. The current parent stays in the list after it is unpublished, so saving the form unchanged keeps the link. A service that already has offerings cannot become one, and a service can have at most 100 offerings.
2. When staff, a monitor episode or a circuit interruption records an outage on the service, every offering linked at that moment is listed under **Affected offerings** on the entry. An offering linked later is not added to outages that already exist.
3. If an outage does not touch an offering, staff choose **Remove** for it on the service's outage page and give the reason. The offering's followers are told the entry was withdrawn, and the removal is kept in the entry's history.

On the employee pages, an offering shows the service's outage as its own status, entry and day mark, with **Part of Mail** linking to the service. The service page lists its published offerings with their current status. Each person is notified once per change: someone who follows both the service and an offering hears under the service's name. An unpublished offering is affected but never announced. An inherited entry shows its summary only when both the offering and the service that recorded it show outage summaries.

On the offering's staff page the inherited entry appears with **Recorded on the parent service**, and it counts toward the offering's recorded availability. Recovery, cancellation and removal are recorded on the service. Choosing **None** under **Offering of** unlinks an offering: its history stays, and later outages on the service no longer affect it. Deleting the service unlinks its offerings, and an offering named in an outage is kept like any item with outage evidence.

## HTTP contract

| Method and path | Who | Behaviour |
|---|---|---|
| `GET /api/openservice/service-status` | Any signed-in account | `current`, `planned` and `services` (`record_id`, `label`, `status`, `status_label`, `following`), plus `now`. |
| `GET /api/openservice/service-status/{id}` | Any signed-in account | `record_id`, `label`, `status`, `status_label`, `days` (90 entries of `date`, `status`, `label`), `entries` newest first (every ongoing entry, up to 100 that ended within the 90 days and the next 100 that have not begun), `following` and `now`. 404 when the service is not published. |
| `POST /api/openservice/service-status/{id}` | Any signed-in account | Body exactly `{"following": true\|false}`; returns the service page. 400 for any other body, 404 when not published. |
| `POST /api/openservice/configuration-items/{id}/status-page` | Administrator | Body exactly `revision`, `label` (1 to 80 characters), `details` and `published` (booleans), plus optional `offering_of` (a parent's record id, or empty for none; left out, the saved parent stays). Returns the settings with `followers`, `offering_of`, `offerings` and `parents` (the services it may be linked to, plus the current parent even when unpublished). 403 for others, 404 for an unknown item, 409 for a stale revision, 400 beyond 250 published services, for a parent that is not a published, top-level service, for a service that has offerings, or beyond 100 offerings. |
| `POST /api/openservice/configuration-items/{id}/outages` | Agent or administrator | Adds `operation: "remove_offering"` with `outage_id`, `revision`, `record_revision`, `offering` and `evidence`. 404 when the offering is not affected, 409 for a cancelled entry or a stale revision. Each outage entry lists `affected` offerings (`record_id`, `label`); an offering's page includes its parent's entries with the parent's `record_id`. |

Entries carry `record_id` (the published service id), `service` (its published label), `kind` (`outage`, `degradation`, `planned`), `kind_label`, `status` (`scheduled`, `ongoing`, `ended`), `begin`, `end` (empty while open) and `message` (empty unless summaries are shown, both on the service and on the service that recorded the entry). The staff outage page also returns `status_page` and `can_publish`. Notification context for these notices resolves to `/service-status/{id}`, the offering's page for an offering notice. The service page also returns `offering_of` (`record_id` and `label` of a published parent, or an empty object) and `offerings` (published offerings with `status` and `status_label`). Migration 124 adds `parent_id` to `os_status_service` and the `os_outage_affected` table; existing services stay standalone. Migration 119 adds `os_status_service` and `os_status_subscription`; existing outages stay staff-only until a service is published.

## Compatibility scope

The 28 November 2026 review covered the ServiceNow Brazil Service Portal service status widgets: Business Service Status, Current Status, Planned Maintenance, Service History, Service Status, the legend and Service Status Subscription. Brazil shows services from `cmdb_ci_service`. It treats an outage as ongoing when its end is empty or later than now, lists planned maintenance in the next five days, shows three months of daily status and lets users subscribe. OpenService has no separate business service class, so an administrator publishes selected configuration items instead. The four status labels follow the Brazil legend, and the optional outage summary mirrors the Current Status widget's **Show outage details** option.

Brazil does not document which events notify a subscriber, by which channel, or how unsubscribing works; the official subscription page lists no options. The begin, end and withdrawal notices above are a local design informed by community descriptions, not verified vendor behaviour. The 2 December 2026 review added the Brazil Service Portfolio Management pages on offerings and outages: an outage opened against a business or technical service adds all child offerings to its affected items, and they can be removed. OpenService follows that at outage creation, one level deep. Brazil does not document who is notified when an offering is affected or whether the portal lists offerings under their service, so those parts are a local design. [Log outages](https://www.servicenow.com/docs/r/it-service-management/service-portfolio-management/create-SPM2-outages.html) · [Service offerings](https://www.servicenow.com/docs/r/it-service-management/service-portfolio-management/SPM2-service-offerings.html)

Not covered: email or SMS delivery of status updates, offering commitments, subscribers and support teams (OS-ITSM-STATUS-05), separate business and technical service classes, status computed directly from monitoring health (monitor episodes and circuit interruptions appear only through the outages they record), the Desktop Assistant outage view and Service Portal widget configuration. [Service status widgets](https://www.servicenow.com/docs/r/platform-user-interface/service-portal/service-status-widgets.html) · [Current Status](https://www.servicenow.com/docs/r/platform-user-interface/service-portal/current-status-widget.html) · [Planned Maintenance](https://www.servicenow.com/docs/r/platform-user-interface/service-portal/planned-maintenance-widget.html) · [Service Status Subscription](https://www.servicenow.com/docs/r/platform-user-interface/service-portal/service-status-subscription.html)

The reference family was Brazil with Patch 2 (W46 hotfix listed on 12 November 2026). This pass kept Java 27 and Spring Boot 4.2.0.

Outages can also be recorded from, and linked to, incidents, problems and changes: see [Outages from incidents, problems and changes](task-outages.md).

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

`sh scripts/verify.sh` passed: 2201 tests with 0 failures, errors or skips; repository JaCoCo line 25091/25091, branch 19174/19174, method 1895/1895. Touched files: `ServiceStatus` 95/95 lines, 71/71 branches, 12/12 methods; `ServiceOutages` 11/11, 106/106, 9/9; `Migrations` 552/552, 268/268, 3/3; `Service` 590/590, 308/308, 39/39; `NoticeTargets` 26/26, 22/22, 3/3; `WebController` 3143/3143, 3051/3051, 46/46.

### Service offerings, 2 December 2026

Before this change the status page refused `offering_of` with 400, and the new offering tests failed on the previous code: the journey at the refused link, the capacity test on the missing `parent_id` column, and the browser journey on the missing **Offering of** field.

Self-hosted Docker walkthrough (PostgreSQL, schema 124) with an administrator, an agent and three employees following Mail web, Mail mobile, and both Mail and Mail web:

- An agent's attempt to link an offering returned 403. Making Mail an offering of its own offering returned 400.
- The agent recorded an outage on Mail. Both offerings were listed as affected, and a duplicate submission returned the same outage.
- The Mail web and Mail mobile followers each got their offering's notice. The person following both got one notice, under Mail. Mail web showed Outage with **Part of Mail**, and Mail listed both offerings as Outage.
- The agent removed Mail mobile: its follower got the withdrawal notice and its status returned to No issues. Removing it again returned 404.
- After an application restart, Mail web was still Outage and Mail mobile No issues.
- Recording recovery on Mail sent the end notice to the Mail web and Mail followers, not to the Mail mobile follower. Mail web returned to No issues with today's mark kept as Outage. Its staff page showed the inherited entry with Mail as its source, counted in its availability. History: create, remove_offering, close.

Automated evidence: `ServiceOfferingsAcceptance` (journey and the 100-offering limit) on SQLite and PostgreSQL, `ServiceStatusBrowserAcceptance.offerings` (administrator link, outage, employee view, removal, with axe in light, dark and mobile layouts), and `MigrationsTest.serviceOfferingsUpgradeKeepsPublishedServicesStandalone`.

```
./mvnw -B '-Dtest=WorkflowTest#serviceOfferings*,PostgresWorkflowTest#serviceOfferings*,BrowserTest#serviceStatusOfferings,MigrationsTest#serviceOfferings*' test
```

`sh scripts/verify.sh` passed: 35 script tests, 2261 Java tests with 0 failures, errors or skips, and the JavaScript coverage check; repository JaCoCo line 25903/25903, branch 19917/19917, method 1970/1970. Touched files: `ServiceStatus` 124/124 lines, 99/99 branches, 14/14 methods; `ServiceOutages` 11/11, 114/114, 9/9; `Service` 599/599, 318/318, 42/42; `Migrations` 582/582, 278/278, 3/3.
