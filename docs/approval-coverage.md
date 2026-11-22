# Covering approvals during leave

A reviewer can arrange coverage in advance. A pending review stays assigned to its original reviewer until someone decides it. During the agreed period the substitute can open an eligible request and approve or reject it under their own account. The ordinary approval gate credits the person who actually decided.

## Desk walkthrough

1. As the reviewer, open **My approvals → Manage approval coverage**. Enter another active staff username, select a record type, and choose the first and last UTC dates. A window covers service requests, incidents, problems, or changes, one type per window. Both dates are inclusive. Overlapping windows for the same reviewer and record type are rejected.
2. As the substitute, open **Reviews you cover**. Open the record link for context. The review shows the requester, original reviewer, proposed state and reason. A pending review created before the window started becomes available when both reviewers have the required access. The original reviewer can still act.
3. Approve or reject the proposal. Rejection requires an explanation. If the transition requires password confirmation, the substitute supplies their own password. When two people respond at the same time, one decision commits.
4. As the fulfiller, advance the reviewed request under the usual state policy. For a laptop request gated on peer approval, the request can now enter fulfillment. An independent fulfiller can complete it and the employee can follow the original request. The substitute's own vote cannot satisfy their own protected transition.
5. Either participant can revisit **Recent decisions under coverage** for up to 50 decisions they can still access. The record history identifies the actual reviewer and the original reviewer. Revoking a window, reaching its end date, or invalidating a participant's account authorization stops new covered decisions. A committed decision remains attributable. Subsequent fulfillment still validates the signer's current authority.

Only a reviewer can schedule or revoke their own coverage. A window grants no record permissions. Both reviewers must qualify for the current proposal, including any assigned group stage. A substitute who requested the review, already reviews the proposal, or owns the submitted service request or employee incident cannot use the window for that proposal. The service also excludes requests and reports owned by the original reviewer. A substitute's own window cannot pass incoming covered work to a third person.

## API and operations

`GET /api/openservice/me/approval-coverage` returns the caller's arrangements, currently eligible reviews and recent decisions. Pending results contain up to 50 entries. Pass the returned `next_before` as `before` for the next page. Dates use UTC on every read and decision, so coverage starts and ends even when background workers are disabled.

Use `POST` on that endpoint with one of these JSON payloads. Scheduling returns the new ID.

```json
{"operation":"schedule","deputy":"DeskDeputy","table":"sc_request","starts":"2026-12-01","ends":"2026-12-05"}
```

```json
{"operation":"revoke","id":"<coverage-id>"}
```

The substitute submits to the ordinary `POST /api/openservice/records/{table}/{record}/approvals/{approval}/decision` endpoint using their own credentials. The stored decision includes `approver_name`, `covered_for` and `cover_id`. A record audit entry ties the grant, principal, acting user and review together. Account security history records who created and revoked the grant. Reassignment of a single pending review remains a separate operation.

Migration 108 preserves pending and decided reviews on SQLite and PostgreSQL. Existing reviews have empty coverage fields. Staff can create a window for a pending review after upgrading. The Docker run requires no new container, credential, or worker setting.

## Documented scope

The 22 November 2026 review used ServiceNow Brazil, with Patch 2 GA confirmed. Service Delegation documents noncascading responsibility. Granular Delegation describes table selection, conditions and the delegate's own access requirements. OpenService implements dated approval coverage for the four native record types above. Conditional delegation rules, task assignment delegation, administrative delegation on another user's behalf and copied email notifications remain open. This comparison does not establish identical vendor roles, Store entitlement or tenant behavior. [Service Delegation](https://www.servicenow.com/docs/r/servicenow-platform/self-service/c_ServiceDelegation.html) · [Granular Delegation rules](https://www.servicenow.com/docs/r/employee-service-management/granular-delegation/create-delegation-rules.html) · [Using Granular Delegation](https://www.servicenow.com/docs/r/employee-service-management/granular-delegation/granular-delegation-use.html) · [Brazil GA announcement](https://www.servicenow.com/community/upgrades-and-patching-blogs/brazil-patch-2-ga-family-release-now-available/ba-p/3618406)

The checked runtime was Java 27 with Spring Boot 4.2.0. [Oracle JDK 27 release](https://docs.oracle.com/en-us/iaas/releasenotes/java-management/jdk-27-release-note.htm) · [Spring Boot system requirements](https://docs.spring.io/spring-boot/system-requirements.html)


## Verification

The HTTP scenario submits a catalog order as an employee, requests a review as desk staff, and exercises the fulfillment gate before and after a substitute's password-confirmed decision. It also tests record restrictions, self-review, duplicate votes, changed group membership, pagination, expiration, revocation, and concurrent decisions. Chromium uses separate reviewer and substitute sessions to schedule coverage, decide, inspect attribution and revoke it. The migration scenario reopens the same database between steps on both supported engines.

```sh
./mvnw -B '-Dtest=WorkflowTest#timedApprovalCoverage,PostgresWorkflowTest#timedApprovalCoverage,BrowserTest#timedApprovalCoverageJourney,MigrationsTest#leaveCoveragePreservesPendingReviewsAcrossUpgrade' test
```

A local Docker qualification upgraded a PostgreSQL installation from schema 107 to 108 with an employee's catalog order and its pending review already present. Coverage and the pending review survived a subsequent application restart. The substitute confirmed the decision, the desk fulfilled the order, and the employee saw it complete. In a separate race, two application containers sharing the same database submitted the original and substitute decisions together. The responses were HTTP 200 and 409, with one recorded decision.

The final feature suite passed 2,114 distinct Java tests, including 167 Chromium and 160 migration tests. All 35 Python tests and the browser JavaScript coverage checks passed. The repository JaCoCo report covered 23,503/23,503 executable lines, 18,322/18,322 branches and 1,782/1,782 methods. Across the four changed Java files, coverage was 3,814/3,814 lines, 3,299/3,299 branches and 69/69 methods.
