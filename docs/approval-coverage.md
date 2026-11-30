# Covering approvals during leave

A reviewer can arrange coverage in advance. A pending review stays assigned to its original reviewer until someone decides it. During the agreed period the substitute can open an eligible request and approve or reject it under their own account. The ordinary approval gate credits the person who actually decided.

## Desk walkthrough

1. As the reviewer, open **My approvals → Manage approval coverage**. Enter another active staff username, select a record type, and choose the first and last UTC dates. A window covers service requests, incidents, problems, or changes, one type per window. Both dates are inclusive. Overlapping windows for the same reviewer and record type are rejected.
2. As the substitute, open **Reviews you cover**. Open the record link for context. The review shows the requester, original reviewer, proposed state and reason. A pending review created before the window started becomes available when both reviewers have the required access. The original reviewer can still act.
3. Approve or reject the proposal. Rejection requires an explanation. If the transition requires password confirmation, the substitute supplies their own password. When two people respond at the same time, one decision commits.
4. As the fulfiller, advance the reviewed request under the usual state policy. For a laptop request gated on peer approval, the request can now enter fulfillment. An independent fulfiller can complete it and the employee can follow the original request. The substitute's own vote cannot satisfy their own protected transition.
5. Either participant can revisit **Recent decisions under coverage** for up to 50 decisions they can still access. The record history identifies the actual reviewer and the original reviewer. Revoking a window, reaching its end date, or invalidating a participant's account authorization stops new covered decisions. A committed decision remains attributable. Subsequent fulfillment still validates the signer's current authority.

Only a reviewer can schedule or revoke their own coverage. A window grants no record permissions. Both reviewers must qualify for the current proposal, including any assigned group stage. A substitute who requested the review, already reviews the proposal, or owns the submitted service request or employee incident cannot use the window for that proposal. The service also excludes requests and reports owned by the original reviewer. A substitute's own window cannot pass incoming covered work to a third person.

## Delegation duties

A duty narrows a window to routine work. For example, a reviewer can hand laptop replacements to one colleague and server purchases to another, and keep everything else.

1. As an administrator, open **Approval coverage → Manage delegation duties** (`/admin/approval-duties`). Give the duty a name, a record type and a condition, for example `short_description=Replacement laptop`. Conditions use the list query syntax: `field=value`, `!=`, `LIKE`, `STARTSWITH`, `ENDSWITH`, `IN`, `NOT IN`, `ISEMPTY` and `ISNOTEMPTY`, joined with `^`. Ordering terms are rejected.
2. As the reviewer, choose the duty under **Duty** and select **Preview coverage**. The preview lists which of your current pending reviews the substitute would get, and which stay with you because they are outside the duty or the substitute cannot take part. It checks your 200 most recent pending reviews and creates nothing.
3. Select **Schedule coverage**. The window shows the duty and its condition.
4. The substitute sees and decides only the reviews that match. Each person must be able to read the record and every field in the condition; otherwise the review stays with the original reviewer. The decision history names the duty.

A whole-type window overlaps every window on that record type. Windows for different duties on the same type may overlap, including with different substitutes. Once a window uses a duty, its condition cannot change. Its name, description and active flag still can. An inactive duty cannot be chosen, its windows show **invalidated**, and its covered decisions are refused until it is active again. The original reviewer can always decide their own reviews.

## API and operations

`GET /api/openservice/me/approval-coverage` returns the caller's arrangements, currently eligible reviews and recent decisions. Pending results contain up to 50 entries. Pass the returned `next_before` as `before` for the next page. Dates use UTC on every read and decision, so coverage starts and ends even when background workers are disabled.

Use `POST` on that endpoint with one of these JSON payloads. Scheduling returns the new ID.

```json
{"operation":"schedule","deputy":"DeskDeputy","table":"sc_request","starts":"2026-12-01","ends":"2026-12-05"}
```

```json
{"operation":"revoke","id":"<coverage-id>"}
```

To cover a duty, send `"duty":"<duty-id>"` in place of `"table"`. Send `"operation":"preview"` with the same fields to see the handover without creating a window. The response has `covered`, `retained` (each entry has a `reason` of `outside_duty` or `not_eligible`), their counts and `truncated`. The page lists active `duties`, each window's `duty_id`, `duty_name` and `duty_condition`, and each recent decision's `duty_name`.

`GET /api/openservice/approval-duties` (administrators only) returns `duties`, each with `duty_id`, `name`, `description`, `table`, `condition`, `active`, `revision`, `updated_at` and `windows` (how many windows use it). `POST` accepts:

```json
{"operation":"create","name":"Laptops","description":"Routine replacements","table":"sc_request","condition":"short_description=Replacement laptop"}
```

```json
{"operation":"update","id":"<duty-id>","revision":1,"name":"Laptops","description":"Routine replacements","condition":"short_description=Replacement laptop","active":false}
```

A stale revision, a duplicate name or a condition change on a duty in use returns 409. An unknown field or table returns 400. Creating and updating a duty are recorded in the administrator's security history. The covered-decision audit entry includes `duty_id`. Migration 120 adds `os_approval_duty` and `os_approval_cover.duty_id`. Existing windows keep an empty duty and cover their whole record type.

The substitute submits to the ordinary `POST /api/openservice/records/{table}/{record}/approvals/{approval}/decision` endpoint using their own credentials. The stored decision includes `approver_name`, `covered_for` and `cover_id`. A record audit entry ties the grant, principal, acting user and review together. Account security history records who created and revoked the grant. Reassignment of a single pending review remains a separate operation.

Migration 108 preserves pending and decided reviews on SQLite and PostgreSQL. Existing reviews have empty coverage fields. The PostgreSQL restore drill verifies both empty values and all previous approval fields when upgrading a pre-108 backup. Staff can create a window for a pending review after upgrading. The Docker run requires no new container, credential, or worker setting.

## Documented scope

The 22 November 2026 review used ServiceNow Brazil, with Patch 2 GA confirmed. Service Delegation documents noncascading responsibility. Granular Delegation describes table selection, conditions and the delegate's own access requirements. OpenService implements dated approval coverage for the four native record types above. On 30 November 2026 it added conditional duties (OS-ITSM-APR-04), modelled on Granular Delegation rules: a table, a condition and a delegate who must already have access. Brazil documents Granular Delegation for employee tasks rather than ITSM fulfillers, so applying it to staff reviews is a local extension. Delegator and delegate user criteria, rule categories, task assignment delegation, administrative delegation on another user's behalf and copied email notifications remain open. This comparison does not establish identical vendor roles, Store entitlement or tenant behavior. [Service Delegation](https://www.servicenow.com/docs/r/servicenow-platform/self-service/c_ServiceDelegation.html) · [Granular Delegation rules](https://www.servicenow.com/docs/r/employee-service-management/granular-delegation/create-delegation-rules.html) · [Using Granular Delegation](https://www.servicenow.com/docs/r/employee-service-management/granular-delegation/granular-delegation-use.html) · [Brazil GA announcement](https://www.servicenow.com/community/upgrades-and-patching-blogs/brazil-patch-2-ga-family-release-now-available/ba-p/3618406)

The checked runtime was Java 27 with Spring Boot 4.2.0. [Oracle JDK 27 release](https://docs.oracle.com/en-us/iaas/releasenotes/java-management/jdk-27-release-note.htm) · [Spring Boot system requirements](https://docs.spring.io/spring-boot/system-requirements.html)


## Verification

The HTTP scenario submits a catalog order as an employee, requests a review as desk staff, and exercises the fulfillment gate before and after a substitute's password-confirmed decision. It also tests record restrictions, self-review, duplicate votes, changed group membership, pagination, expiration, revocation, and concurrent decisions. Chromium uses separate reviewer and substitute sessions to schedule coverage, decide, inspect attribution and revoke it. The migration scenario reopens the same database between steps on both supported engines.

```sh
./mvnw -B '-Dtest=WorkflowTest#timedApprovalCoverage,PostgresWorkflowTest#timedApprovalCoverage,BrowserTest#timedApprovalCoverageJourney,MigrationsTest#leaveCoveragePreservesPendingReviewsAcrossUpgrade' test
```

A local Docker qualification upgraded a PostgreSQL installation from schema 107 to 108 with an employee's catalog order and its pending review already present. Coverage and the pending review survived a subsequent application restart. The substitute confirmed the decision, the desk fulfilled the order, and the employee saw it complete. In a separate race, two application containers sharing the same database submitted the original and substitute decisions together. The responses were HTTP 200 and 409, with one recorded decision.

The final feature suite passed 2,114 distinct Java tests, including 167 Chromium and 160 migration tests. All 35 Python tests and the browser JavaScript coverage checks passed. The repository JaCoCo report covered 23,503/23,503 executable lines, 18,322/18,322 branches and 1,782/1,782 methods. Across the four changed Java files, coverage was 3,814/3,814 lines, 3,299/3,299 branches and 69/69 methods.

### Delegation duties, 30 November 2026

Before this change a window always covered every review of its record type, and `/api/openservice/approval-duties` returned 404.

Self-hosted Docker walkthrough (PostgreSQL, schema 120) with an administrator, a reviewer, two substitutes and an employee:
- An agent's attempt to create a duty returned 403; a condition on an unknown field returned 400. The administrator created **Laptops** (`short_description=Replacement laptop`).
- The employee ordered a replacement laptop and a server; the desk requested the reviewer's review of each.
- The reviewer's preview handed over the laptop request and kept the server request (`outside_duty`), and created no window. After scheduling, a whole-type window for another substitute returned 409.
- After an application restart, the substitute saw only the laptop review. Deciding the server review returned 403.
- Changing the condition of the used duty returned 409. With the duty inactive, the window showed **invalidated** and the laptop decision returned 403. After reactivation the substitute approved it for the reviewer, and a repeat returned 409.
- The desk moved the laptop request to fulfilling and the employee saw it. The server review was still requested from the reviewer. The reviewer's history read "Deputy approved for Owner under Laptops". Security history recorded the duty creation, the scheduling and both updates.

Automated evidence: `ApprovalDutiesAcceptance` (`WorkflowTest#approvalDuties` on SQLite and PostgreSQL) covers administration, validation, preview, overlap, matching, hidden condition fields, deactivation and the audit entry. `WorkflowTest#approvalDutiesPreviewLimits` checks the 200-review and 50-entry preview limits, skipped and ineligible reviews, a condition field only the reviewer can read, and the 200-duty limit. `BrowserTest#approvalDutiesJourney` runs the administrator, reviewer and substitute journey with axe in light, dark and mobile layouts, then deactivates the duty from its edit form and checks that the window shows invalidated. `MigrationsTest#approvalDutiesUpgradeKeepsWholeTypeCoverage` checks that windows from before the upgrade still cover their record type.

```sh
./mvnw -B '-Dtest=WorkflowTest#approvalDuties*,PostgresWorkflowTest#approvalDuties*,BrowserTest#approvalDutiesJourney,MigrationsTest#approvalDutiesUpgradeKeepsWholeTypeCoverage' test
```

`sh scripts/verify.sh` passed: 2208 tests with 0 failures, errors or skips; repository JaCoCo line 25219/25219, branch 19288/19288, method 1909/1909. Touched files: `ApprovalDuties` 62/62 lines, 50/50 branches, 12/12 methods; `ApprovalCoverage` 136/136, 88/88, 9/9; `Approvals` 239/239, 126/126, 14/14; `Migrations` 556/556, 270/270, 3/3; `WebController` 3169/3169, 3071/3071, 46/46.
