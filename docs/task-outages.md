# Outages from incidents, problems and changes

An agent working an incident, problem or change records the outage it describes without leaving the record, or links the record to an outage someone already recorded. The outage lists every linked record, and each record lists its outages with their current status. This follows the Brazil Task-Outage Relationship (`com.snc.task_outage`).

## Record an outage from a record

1. Open the incident, problem or change and choose **Outages**. Only administrators and agents see the link; other roles get 403.
2. Under **Record an outage from this record**, search for the affected configuration item, then choose it.
3. Choose the observation type (unplanned outage, planned maintenance or degradation), and enter a summary, the begin time, an optional end time and the observed evidence. Times are UTC instants ending in `Z`. Planned maintenance needs an end.
4. Choose **Record outage and link it**.

The outage is stored on the configuration item exactly as if it had been recorded there: it appears in the item's outage history and recorded availability, on its employee status page if published, and on any offerings that inherit it. Followers get the same start, end and withdrawal notices. The record shows the link as **recorded from this record**, and its history gains an `outage.recorded` event.

Submitting the same form twice records one outage and one link: the form carries a request identity. This holds even if the item was edited in between.

## Link an outage already recorded

Under **Link an outage already recorded**, the page lists up to 50 ongoing or scheduled outages that are not linked to this record yet, newest first. Choose **Link** next to one. Linking twice changes nothing. A cancelled outage cannot be linked (409). Each record links at most 50 outages, and each outage at most 200 records.

**Unlink** removes only the link and records `outage.unlinked`; the outage and its evidence stay on the configuration item.

## What each side shows

- On the record: each linked outage with its item, summary, type, current status (scheduled, ongoing or ended), begin and end, and whether it was recorded from this record. Recovery is recorded on the item, through **Record recovery or changes on …**; every linked record then shows the outage as ended.
- On the item's outage page: **Linked records**, by number, marking the one it was recorded from. Records the viewer cannot read are counted ("and 1 you cannot open", or "3 you cannot open" when none is readable), not named.

Outages on items the viewer cannot read are never described: they are left out of the linkable list, counted on the record ("1 linked outage is on items you cannot open."), and linking one by id is refused. Field read rules apply too: an item name or record summary the viewer may not read is left out, and the page names the item "Configuration item". Linking and unlinking need update rights on the record. An agent who can read but not update it sees the links without the forms. Recording an outage also needs update rights on configuration items: without them the record form is not shown and the create operation returns 403. Deleting a record removes its links but keeps the outage.

## HTTP contract

`GET /api/openservice/task-outages/{incident|problem|change_request}/{sys_id}` returns `result` with:
- `task` (the record), `table`, `can_edit` (update rights on the record), `can_record` (also update rights on configuration items), `request_id`, `now`, and `hidden_outages`, the count of linked outages on unreadable items;
- `outages`: linked entries with `outage_id`, `record_id`, `ci` (null when the item name is not readable), `kind`, `summary`, `status`, `begin`, `end` and `origin` (true when recorded from this record);
- `open`: up to 50 linkable entries on readable items, in the same shape;
- `query` and `items`: configuration items matching the optional `q` (the reference search, 20 results; empty when the viewer cannot search items).

Any query parameter other than `q`, or a `q` over 200 characters, returns 400. An unknown record returns 404.

`POST` the same path with JSON:
- `{"operation":"create","ci","request_id","kind","begin","end","summary","evidence"}`; any other field returns 400. The outage validation is the same as on the item's outage page. Replaying a `request_id` whose outage has since been cancelled returns 409 and links nothing. A `request_id` already used on the item page or by another record returns 409 and links nothing; only the record that recorded the outage can replay it, even after unlinking it.
- `{"operation":"link","outage_id"}` or `{"operation":"unlink","outage_id"}`. Unknown outages return 404, cancelled ones 409, and unlinking an outage that is not linked returns 404.

Each answers with the refreshed page. The browser form posts to `/record/{table}/{sys_id}/outages`. On the item's outage page API, every entry gains `tasks`: `visible` (each with `table`, `sys_id`, `number`, `short_description` and `origin`; a field the viewer may not read is null) and `hidden`, a count.

Schema 125 adds `os_task_outage(outage_id, task_id, task_table, origin, created_at)`; existing outages stay unlinked.

## Compatibility scope

Brazil adds Create Outage to incident and problem forms (and change requests on new instances) for the itil and admin roles. Its outage form records the configuration item, type, begin, end, short description and parent task number. Its Tasks related list on the outage associates more incidents, problems or changes. OpenService provides the same journey on its own pages, with one configuration item per outage, as the Brazil form has.

Not covered: administrators extending the action to other task tables, the Now Assist agent that creates outages for a change request (OS-ITSM-STATUS-06), and the incident form's Service and Service offering fields. Brazil's basic domain separation has no counterpart; OpenService checks record read and update rights instead.

Sources (Brazil, pages updated 10 September 2026, retrieved 2026-12-02 and 2026-12-03): [Task Outage](https://www.servicenow.com/docs/r/it-service-management/task-outage/task-outage.html) · [Create an outage from a task](https://www.servicenow.com/docs/r/it-service-management/task-outage/t_CreateAnOutageFromATask.html) · [Associate a task with an outage](https://www.servicenow.com/docs/r/it-service-management/task-outage/t_AssociateATaskToAnOutage.html) · [Activate Task-Outage Relationship](https://www.servicenow.com/docs/r/it-service-management/task-outage/activate-task-outage.html) · [Add the Outage UI action to another task form](https://www.servicenow.com/docs/r/it-service-management/task-outage/t_AddTheUIActionToAnotherTaskForm.html) · [Create outages for a change request](https://www.servicenow.com/docs/r/it-service-management/now-assist-for-it-service-management-itsm/now-assist-itsm-aiagents-create-outages-for-a-change-request.html)

## Verification

Before this change the record outage route returned 404, `os_task_outage` did not exist and the incident page had no **Outages** link. The new journey, capacity and browser tests failed on the previous code for those reasons.

Self-hosted Docker walkthrough (PostgreSQL, schema 125) with an administrator, an agent and a requester who follows the published Payroll service:

- The requester's request for the incident's outage page returned 403.
- The agent searched "Payroll portal" from the incident and recorded an outage on it. A duplicate submission kept one outage and one link.
- The follower received `Payroll: Outage since …` once, and the employee status page showed Outage.
- The agent linked the problem. The item's outage page listed `INC0000003` (recorded from it) and `PRB0000004`.
- After an application restart, both records still listed the outage.
- The agent recorded recovery on the item. Both records showed it as ended, and the employee status returned to No issues.
- Unlinking the problem returned 200, and a second unlink returned 404. The stored links and the incident's `outage.recorded` event remained.

Automated evidence: `TaskOutagesAcceptance` (journey and capacity, on SQLite and PostgreSQL), `TaskOutagesBrowserAcceptance` (keyboard journey, light and dark accessibility, mobile width) and `MigrationsTest#taskOutagesUpgradeKeepsOutagesUnlinked`.

```
./mvnw -B '-Dtest=WorkflowTest#taskOutages*,PostgresWorkflowTest#taskOutages*,BrowserTest#taskOutages*,MigrationsTest#taskOutages*' test
```

`sh scripts/verify.sh` passed: 35 script tests and 2300 Java tests with 0 failures, errors or skips; repository JaCoCo line 26014/26014, branch 19997/19997, method 1978/1978. Touched files: `TaskOutages` 91/91 lines, 46/46 branches, 6/6 methods; `ServiceOutages` 12/12, 116/116, 10/10; `Service` 600/600, 318/318, 42/42; `Migrations` 586/586, 280/280, 3/3; `WebController` 3225/3225, 3139/3139, 46/46.
