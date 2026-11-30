# Respond to an outage reported by several employees

An agent can manage the common outage from one incident. Each employee keeps their original incident number, public conversation and decision about whether the repair worked for them.

## Desk and employee walkthrough

1. Have two employees use **Report a problem**. At the desk, open the incident that will coordinate the outage, start work, and select **Related incidents**. Enter the other incident's number and select **Link incident**. The desk can link existing native incidents as well as employee reports. Each child can belong to one parent.
2. Choose **Waiting for** and put the parent on hold. Waiting for a vendor, change or problem updates eligible children and records the reason on each. Waiting for a caller affects only that caller's report. Returning the group to **In progress** clears its active hold reasons.
3. Enter an update suitable for *every* affected reporter and select **Resolve and share update**. Each newly resolved report receives the same public reply. Internal notes and other employees' conversations stay on the records where they were written.
4. The employee opens their receipt, reads the update and supplies a response. **Confirm and close my report** closes that report. **Reopen my report** puts only that report back in progress, even when it is the parent. If staff reopen the parent from the incident record, eligible children return to work too. A closed child stays closed.
5. Use **Unlink** if the investigation establishes a different cause. Unlinking keeps the incidents, their history and their public replies. Remove its incident links before deleting a record.

| Desk action on the parent | Effect on children |
|---|---|
| Start work or return to work | Eligible children enter In progress. |
| Wait for a caller | Children retain their own state and hold reason. |
| Wait for a change, problem or vendor | Open children receive the same hold reason. Resolved and closed children keep their state. |
| Resolve with a public message | Eligible children resolve with that message. Already resolved or closed children keep their previous decision and replies. |
| Close the parent | Children keep their own state. |
| Propose or declare the parent as a major incident | The major-incident workbench governs the response. Standard group updates stop. |

## API and persistence

Desk agents can read or post to `/api/openservice/incidents/{id}/family`. A GET returns the incident, visible parent and children, hold reason and major-incident flag. The desk uses the returned `can_update`, `can_hold` and `can_resolve` flags to show the controls available under the current role, state transitions and journal policy. POST actions require the current parent `sys_mod_count` as `revision`. Use `link` or `unlink` with the child `number`, `hold` with a `reason` of `caller`, `change`, `problem` or `vendor`, and `resolve` with a public `message`. Stale submissions return HTTP 409. Refresh before acting again.

Ordinary record updates still run native state-transition, authorization, audit and service-clock rules. A grouped hold or resolution needs its reason or public message. If an agent lacks access to a child required for the update, the transaction rolls back, including earlier incident updates and journal entries. Linking grants no additional access.

The reporter can POST `accept` or `reopen` with the receipt's current `revision` and a `message` to `/api/openservice/reported-incidents/{id}`. Intake uses the desk’s configured assignment group, including when that group is a private typed reference. Employees can respond without directory access to the group. Other reference fields retain their usual access checks. The receipt is available only while the reporter retains access. The receipt exposes each decision only when the current state, permitted transitions and write permissions allow it. Read-only reporters can still read permitted replies. The browser uses the same decisions and protects form submissions against cross-site requests.

Migration 106 adds the relationship and current-hold tables to SQLite and PostgreSQL. Existing reports start without a group. Audit records retain earlier transitions and hold reasons.

## Qualification

The HTTP journey runs on SQLite and PostgreSQL. It covers simultaneous staff resolutions, stale revisions, restricted child access, transaction rollback and separate employee decisions. The Chromium journey uses a desktop staff session and a separate mobile requester session. It checks both color schemes. Migration tests open databases with existing incidents at version 105, apply version 106 and read back the group and hold reason after restart.

A fresh local Docker image also ran against PostgreSQL 17. Two employees reported an outage, staff coordinated the hold and shared a resolution, and a duplicate submission produced no additional reply. After restarting the app container, one employee reopened their report and the other closed theirs. Each employee could access only their own receipt.

At commit `1f0b580`, the combined Java suite covered 2,105 tests including 166 Chromium journeys. JaCoCo records 23,272 of 23,272 executable lines, 18,212 of 18,212 branches and 1,764 of 1,764 methods across the application. All five changed Java production files reach each threshold individually. The browser JavaScript checks and 35 Python tests also pass.

To repeat the focused checks in a development checkout, use the project JDK and Chromium test prerequisites and keep Docker running for PostgreSQL.

```sh
./mvnw '-Dtest=WorkflowTest#standardIncidentFamily,PostgresWorkflowTest#standardIncidentFamily,BrowserTest#standardIncidentFamilyJourney,MigrationsTest#incidentRelationshipsSurviveUpgradeAndRestart' test
```

## Reference and scope

The 22 November 2026 review used ServiceNow Brazil. Its standard incident synchronization is documented for instances with the Incident Management Best Practice – Kingston plugin active. OpenService implements the behavior through its own roles, storage and workbench. Scope here is one level of related standard incidents and explicit decisions by staff and employees. The subsequent [incident closure policy](incident-closure.md) adds a response window and portal follow-up. Resolution-email follow-up and AI-assisted resolution drafting remain open. Commanders can now schedule [major-incident briefing reminders](major-incident-briefings.md). Exact plugin builds and behavior against a licensed tenant remain unverified. [State synchronization](https://www.servicenow.com/docs/r/it-service-management/incident-management/parent-child-state-sync.html) · [Reopening incidents](https://www.servicenow.com/docs/r/it-service-management/incident-management/reopening-incident.html) · [Major incident communications](https://www.servicenow.com/docs/r/it-service-management/service-operations-workspace/configure-comm-plan-mim-sow.html) · [Resolution-note generation](https://www.servicenow.com/docs/r/it-service-management/now-assist-for-it-service-management-itsm/resolve-incident-now-assist.html)
