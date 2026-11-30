# API scope — Java foundation 0.2

New native operation endpoints, input shapes and authorization boundaries are specified in [platform expansion](platform-expansion-2026-11-16.md#http-contracts).

Use JSON and authenticated Basic requests, or a logged-in session with `X-CSRF-Token` for writes. Browser-originated Basic requests also require CSRF; see the browser-write contract below. Table names are listed at `GET /api/openservice/schema`. Administrator can create/delete/update; agent can create/update; reader can read subject to record visibility and field permissions. Requesters are restricted to their own requests. Accounts share one instance; this is not tenant isolation.

| Route | Behavior |
|---|---|
| `GET /api/now/table/{table}` | List records in a `result` array; `X-Total-Count` and pagination links |
| `POST /api/now/table/{table}` | Create a record; 201, result object and Location |
| `GET /api/now/table/{table}/{sys_id}` | Get one record and an ETag revision |
| `PATCH` or `PUT` at the same route | Update provided fields; optional `If-Match: "revision"` |
| `DELETE` at the same route | Administrator-only deletion; 204; preserves deletion audit |
| `GET /api/openservice/schema` | OpenService-owned dictionary; not the native sys_dictionary API |
| `POST /api/openservice/users` | Admin-only creation with name, password (15–1024 characters), role and optional first-sign-in password replacement |
| `POST /api/openservice/import/{table}?dry_run=true` | Preview migration; `false` commits an error-free batch |
| `GET /export/{table}` | Export current records merged with preserved source-only fields |
| `GET /export/{table}?source=true` | Export original imported rows; native records use current values |
| `GET /healthz` | Unauthenticated database readiness check |

## Local accounts

`POST /api/openservice/users` requires `name`, `password`, and `role`, with optional boolean `require_password_change` (default false when omitted). Unknown keys and non-boolean flags are rejected. When true, creation and the password-replacement requirement are atomic; ordinary workspace and API access remain blocked until a successful change or recovery. The browser Create account form defaults to requiring a replacement, preserves the selection after validation failures and permits an explicit opt-out. Invitation recipients choose their own password and are not implicitly flagged. Names contain 1–80 ASCII letters or digits and are case-sensitive; passwords contain 15–1024 characters; roles are `admin`, `agent`, `reader`, or `requester`. A successful creation returns 201 with `{"result":{"name":"...","role":"..."}}`. Invalid fields or a duplicate name return 400 using the existing error envelope. Duplicate creation never changes an existing account. The 1024-character maximum is now enforced on both the API and browser form; the earlier API had no explicit maximum.

The original OpenService browser workspace is `GET /admin/accounts`: administrator-only, 25 users per page ordered by stored username, with the current account identified. Only IDs, names, roles and activation state are selected for the list; password hashes are never rendered. Optional `page` defaults to `1`; only a single positive integer of up to six digits is accepted, and pages beyond the list return 400. Unknown parameters also return 400. Database collation determines name ordering.

`POST /admin/accounts` accepts form fields `name`, `password`, and `role` plus the session CSRF token. The role defaults to `reader`. Success redirects (302) to the current account-list page and displays a confirmation; invalid input returns the form with an inline error (400), preserving the username/role but never the password. Both creation routes use the same validation, password hashing and persistence. Unauthenticated browser requests redirect to login; authenticated non-admins receive 403, and session writes without valid CSRF receive 403. All HTML forms require a session-bound CSRF token, including when authenticated with Basic credentials.

This is local account onboarding, not a ServiceNow `sys_user` API. Staff roles can read workspace-visible records subject to configured field policies. Requesters can read only records created through their own request intake, additionally constrained by record visibility. Account deactivation, recovery and private/group/field access are described below; SSO and inherited roles remain open.

## Table requests

List parameters: `sysparm_query`, `sysparm_fields`, `sysparm_limit` (1–10000; default 10000), `sysparm_offset` (default 0), `sysparm_suppress_pagination_header` and `sysparm_no_count` (true/false; default false). A single-record GET supports only `sysparm_fields`. Unsupported parameters fail rather than silently changing results.

The query subset supports `field=value`, `field!=value`, string `LIKE`, `STARTSWITH`, `^` conjunction, `ORDERBYfield` and `ORDERBYDESCfield`. This is not the full encoded-query grammar. No OR/NQ, dot-walking, dynamic filters, JavaScript, ACL-dependent counts or reference display modes. Sorting and filtering execute in the database. SQLite and PostgreSQL may differ in text collation.

Writes accept only known editable fields, with string values. Unknown/read-only fields and unsupported query parameters fail. A non-empty summary is required. State transitions are constrained by the OpenService dictionary, and change approval/rejection needs an admin. This intentionally differs from unconstrained native table writes and does not reproduce ServiceNow business rules.

The current error envelope is `{error:{message,detail},status:"failure"}`; messages and exact error semantics are OpenService-specific. No XML, OAuth, request impersonation or native script execution is claimed. Source reference: [Australia Table API](https://www.servicenow.com/docs/r/australia/api-reference/rest-apis/c_TableAPI.html), retrieved 2026-11-13; the unversioned documentation URL returned Brazil, so Australia was explicitly selected.

## Count aggregates

`GET /api/now/stats/{table}?sysparm_count=true` returns `{result: {stats: {count: "N"}}}`. Supports the existing encoded `sysparm_query`, comma-separated `sysparm_group_by`, and `sysparm_order_by=COUNT` or a grouped field, optionally suffixed `^DESC`. Grouped results are arrays with `stats` and `groupby_fields`; empty grouped results are `[]`. Counts use the full selection, independent of Table API pagination. `sysparm_display_value=false` is the only supported display mode. Unknown/repeated parameters, invalid groups, and other aggregate functions fail explicitly. Existing authentication and reader permissions apply.

### Membership filters

Table and Aggregate APIs accept `fieldINa,b` and `fieldNOT INa,b` in sysparm_query. These match stored literal values; list order and duplicate values do not duplicate records. Combine with existing ^ AND and ORDERBY terms. List membership is evaluated in the database before pagination/grouping/counts. Supports 1–100 nonempty comma-separated values, without whitespace trimming or comma/caret escaping. Unknown fields and malformed lists return 400. There is no display-value/reference resolution, dynamic JavaScript, hierarchy membership or OR grammar. Empty stored strings are ordinary values and satisfy NOT IN when absent from the list; SQL NULLs do not match either operator.


## Attachment API

Authenticated `GET /api/now/attachment` lists metadata in `result`, with optional `sysparm_query` exact equality filters on `sys_id`, `file_name`, `table_name` and `table_sys_id`, joined by `^`, plus ordering on those fields. Pagination uses `sysparm_limit` (1–1000; default 1000) and nonnegative `sysparm_offset`. Field projection is not supported. Unknown/repeated parameters, malformed filters and unsupported fields return 400. Results exclude attachments whose parent record is absent.

`GET /api/now/attachment/{sys_id}` returns one metadata object. `GET /api/now/attachment/{sys_id}/file` returns stored bytes using the recorded content type (legacy/browser uploads default to `application/octet-stream`), a sanitized attachment filename and an `X-Attachment-Metadata` JSON header. All local roles may read; unauthenticated API requests receive 401, missing/orphan attachments 404. Parent-record deletion removes its attachments. This is a bounded local read contract; binary upload is described below; attachment updates are not implemented. Browser attachment upload remains supported for agents and administrators.

### Binary attachment upload

`POST /api/now/attachment/file?table_name=incident&table_sys_id=<id>&file_name=<name>` accepts raw bytes, including an empty file and files up to 5 MiB. All three query parameters must be nonblank and unique; other parameters fail with 400. Supply a concrete valid `Content-Type` of at most 255 characters; missing/invalid media types return 415. Multipart form uploads are rejected here with 415; this endpoint accepts a raw file body. The parent must exist in the requested table (404 otherwise). Admin and agent may upload, readers receive 403, unauthenticated requests 401. Session clients must supply `X-CSRF-Token`; raw file bytes are never parsed as form fields.

Success is 201 with `{result: <metadata>}` and `Location` pointing to the metadata endpoint. Stored bytes and content type round-trip through both download routes. Filenames use the existing safe ASCII normalization and 255-character cap. Oversize files return 413. Persistence and the attachment audit event commit together; the parent revision is unchanged. Startup adds a content-type column to existing SQLite/PostgreSQL attachment tables, defaulting old rows to octet-stream. Startup upgrades are now serialized and journaled; use planned downtime and the platform upgrade procedure. Limits, role mappings and filename rules are OpenService choices; there is no malware scanner or vendor-instance parity claim.

### Attachment deletion

`DELETE /api/now/attachment/{sys_id}` is restricted to local administrators and returns 204 with no body. It removes only that attachment, preserves its parent and prior events, and records an `attachment_deleted` event with ID, name and actor in the same transaction. Missing/orphan files return 404. Agents/readers receive 403, missing authentication 401; session mutations require CSRF. Query parameters fail with 400; DELETE on the collection or `/file` route returns 405. Authorization is OpenService's local policy, not a reproduction of ServiceNow ACLs.

### Multipart attachment upload

`POST /api/now/attachment/upload` accepts `multipart/form-data` with exactly the form fields `table_name` and `table_sys_id` and exactly one file part named `uploadFile`, matching the official Australia example. The file part must have a nonblank filename and a concrete Content-Type. Query parameters, repeated/extra fields, missing/multiple/unexpected file parts and blank fields return 400; non-multipart requests or missing/invalid file media types return 415. Missing parents return 404. Binary limits (empty through 5 MiB), filename normalization, role/CSRF checks, metadata/Location, persistence and audit behavior match the raw-file endpoint. Session clients use the `X-CSRF-Token` header. Responses contain the existing local metadata subset, not every native vendor field.

## Versioned Table API routes

The existing Table CRUD subset also accepts `/api/now/v1/table/{table}[/{sys_id}]` and `/api/now/v2/table/{table}[/{sys_id}]`. They share stored records, authentication, role/CSRF rules, input validation, field projection and revision checks. Location and pagination links retain the requested version. In accordance with the Australia reference, a v1 collection read with no returned records yields 404; v2 and unversioned collection reads return 200 with an empty result array. Unsupported versions return 404. These routes implement the documented local subset, not every historical behavior of either vendor API version. Versioned Attachment and Aggregate routes remain outside this slice.

## Empty-value query predicates

Table and count Aggregate APIs accept `fieldISEMPTY` and `fieldISNOTEMPTY`, with no operand. Missing JSON keys, JSON null and empty strings match ISEMPTY; whitespace and other stored text match ISNOTEMPTY. Predicates run in SQL before pagination/grouping/counting and combine with existing AND and ordering terms. Unknown fields, an appended operand, and unsupported OR syntax return 400. These are stored-value semantics; reference/display-value resolution and native scripting are not implied.

## Literal suffix queries

`fieldENDSWITHvalue` is available to Table and count Aggregate APIs and combines with AND, ordering and pagination. Values are bound parameters: percent, underscore, backslash, quotes and Unicode are literal characters. An empty suffix matches every non-null string, including an empty one; SQL nulls do not match. Unknown fields/operators return 400. String LIKE-family queries use the existing database comparison policy (SQLite's default ASCII-insensitive LIKE; PostgreSQL's case-sensitive LIKE); cross-database case folding and vendor collation parity are not claimed.

## Literal negative substring queries

`fieldNOT LIKEvalue` (with a space in `NOT LIKE`) selects non-null stored strings that do not contain the literal value. It shares the LIKE-family escaping/comparison policy above and runs before Table pagination and Aggregate counts. Empty stored strings match when the operand is nonempty; an empty operand selects no records. SQL null/missing values are excluded. Unknown fields and the unsupported spelling `NOTLIKE` return 400. AND composition and ordering are supported.

## Pagination-header suppression

For Table collection reads, `sysparm_suppress_pagination_header=true` omits the Link header. It preserves records, filtering, projection, pagination and X-Total-Count. Omitted or explicit false retains the existing links; generated links preserve the false flag. Only literal lowercase true/false is accepted; invalid/repeated values return 400. The flag applies to unversioned/v1/v2 collection routes, including empty v2/unversioned results, and is not supported on individual-record reads.

## Collection reads without a total-count query

`sysparm_no_count=true` skips SQL COUNT(*) and omits X-Total-Count. The query reads at most limit+1 rows, returns at most limit, and uses the extra row to decide whether to emit a next-page link. As a local pagination policy, first/previous/next links are available when applicable and the last link is omitted because the total is unknown. Links retain no_count and other query parameters. Combining it with pagination-header suppression omits both headers. Omitted/false preserves normal counting and links. Strict boolean validation and existing filters/projection/limits/versioned empty-result rules still apply; the flag is collection-only. This removes the count query, not the cost of large offsets or filtering.

## Attachment metadata ordering

Attachment collection `sysparm_query` accepts `ORDERBYfield` and `ORDERBYDESCfield` for sys_id, file_name, table_name and table_sys_id. Multiple ordering terms and equality filters combine with ^. Ordering runs in SQL before limit/offset; sys_id ascending is the stable final tie breaker, and the default order remains sys_id ascending. Unknown/empty/injected fields, unsupported size_bytes ordering, malformed terms and repeated query parameters fail with 400. File bytes are unaffected. This does not add full Table encoded-query grammar to attachments.

## Current account identity

`GET /api/openservice/me` accepts Basic authentication or an authenticated browser session and returns `{"result":{"user_id":"<32 hex characters>","name":"<username>","role":"admin|agent|reader"}}`. No query parameters are supported. Anonymous/invalid authentication returns 401. Identity IDs are generated by OpenService, unique and stable across restart; account-creation inputs and responses remain unchanged. Sessions bind to the ID, so username reuse cannot transfer an old session. Sessions created before the identity migration must sign in again. This endpoint is an OpenService extension.

## Browser session revocation

All local roles may use `GET /account` and `POST /account/sessions/revoke` with the session CSRF token, or `POST /api/openservice/me/sessions/revoke` with an empty JSON object. API success is `200 {"result":{"revoked":true}}`; browser success redirects to login. No query arguments or target-user parameters are accepted. The caller's browser sessions fail authentication on their next request, including the caller's current session. Credentials remain valid and new login is allowed. Existing sessions must sign in again after migration 3; revocation does not stop an already-running request, disable Basic authentication or replace deactivation.

## Administrative account state

Administrators may `PATCH /api/openservice/users/{user_id}/status` with exactly `{"active":true}` or `{"active":false}`. Success returns the target's ID, name, local role and boolean active state. Invalid input/query arguments return 400, unknown IDs 404, unauthorized actors 403, and attempts to deactivate the last active browser-enabled administrator 409. Identical state updates are idempotent. The `/admin/accounts/{user_id}` page offers the same operation with CSRF-protected forms.

Inactive accounts cannot authenticate through login, existing browser sessions or Basic requests. Reactivation preserves the identity/password but requires a fresh browser login. The account and its historic records are retained. State changes serialize and recheck administrator authority to protect the last active administrator under concurrent requests. This does not cancel already-running transactions or implement record/field ACLs.

## Administrative role changes

`PATCH /api/openservice/users/{user_id}/role` requires an active administrator and exactly `{"role":"reader"}`, `{"role":"agent"}` or `{"role":"admin"}`. It returns 200 with ID/name/role/active fields; errors follow the account-state endpoint. The final active browser-enabled administrator cannot be demoted. Effective changes revoke browser sessions; Basic credentials remain valid under the new permissions. Inactive accounts stay inactive. The account-detail page has a separate role form (`operation=role`) with CSRF protection. Repeating the current role does not revoke sessions.

## Self-service password changes

`POST /api/openservice/me/password` requires exactly `current_password` and `new_password`; the latter must differ and contain 15–1024 Unicode code points. Invalid input or an incorrect current secret returns 400, unauthenticated/inactive accounts return 401, and query parameters are rejected. Success is `200 {"result":{"changed":true}}`. Every role may change only its own password. Updates serialize; the previous credential cannot win two concurrent changes. All browser sessions are revoked and old Basic credentials fail. The `/account` form posts the same fields with CSRF to `/account/password`; success redirects to login, errors render without retaining passwords. Recovery without the current secret is a separate capability. Current-password verification uses the shared durable attempt limit: five incorrect verifications within the existing five-minute identity window cause later attempts to return 429 with `Retry-After: 300`, including the browser form. Failed attempts survive rollback and restart. After verification commits, mutation locks are reacquired and the original caller security revision is checked; a concurrent revocation returns 401 without changing credentials.

## Account security events

Administrator or independently granted audit-viewer GET `/api/openservice/security-events` returns `{"result":[...],"next_before":"..."}` containing at most 100 rows ordered by descending database sequence allocation. Fields: `event_id`, `occurred_at` (UTC), `actor_id`, `actor_name`, `target_id`, `target_name`, `action`, `detail`. Cursor/download arguments are described below; event mutation methods are unavailable. Supported successful events include `account.created`, `account.state_changed`, `account.role_changed`, `account.password_changed` and `account.sessions_revoked`. Only state/role events carry before/after values; creation carries the role. No password or session secret is stored. The administrator Security events page renders the same window. Older events can be browsed/downloaded by cursor; authentication attempts have a separate journal. Tamper-resistant archival remains open.

## Browser-session lifetime

Browser authentication has an eight-hour absolute lifetime from successful login, checked on every request, plus the configured 30-minute servlet inactivity timeout. Expired or pre-upgrade timestamp-less sessions require a fresh login (browser redirect/API 401). The expired server session is invalidated and CSRF state renewed. Activity cannot extend the absolute lifetime. Basic requests authenticate independently and do not renew a browser session.

## Manual invitations

Administrator-only `/api/openservice/invitations` supports GET (latest 100 sanitized rows) and POST with exactly `name` and `role` (201 with metadata and a one-time `accept_path`). Names/roles follow local account rules; existing users return 400. A replacement revokes pending invitations for that username. No query arguments are accepted. `POST /api/openservice/invitations/{invite_id}/revoke` accepts an empty object and returns metadata; unknown IDs return 404 and accepted invitations 409. Repeated revocation preserves the first revoker. `/admin/invitations` provides the same creation/list/revoke workflow with CSRF-protected forms.

`GET /join/{token}` presents a valid invitation; POST requires its session CSRF token and a `password` of 15–1024 characters. Success creates the named account with the administrator-selected role and redirects to login without signing the recipient in automatically. Invalid, expired, used or revoked tokens return 400. Tokens expire after 24 hours and are invalidated by the issuer’s role/state/password/session-revocation changes. Re-activation or promotion does not restore an old link. Acceptance is single-use and transactional. Raw tokens appear only in the creation response/link, are stored only as SHA-256 digests, and are absent from lists/security events. Issuance/revocation metadata remains in the invitation journal; acceptance emits `account.created` and `account.invitation_accepted` security events. This manual channel does not send email or verify addresses.

## Administrator-assisted password recovery

`POST /api/openservice/users/{user_id}/recovery` requires an active administrator and exactly `{"current_password":"the administrator’s current password"}`. Success is 201 with a one-time relative `reset_path` and UTC `expires_at`. Incorrect confirmation/invalid bodies return 400, unknown users 404, inactive targets 409 and unauthorized actors 403. Confirmation uses the shared persistent authentication limit: after five failures, later attempts return 429 with `Retry-After: 300` until the fixed five-minute window expires. Attempt evidence commits before business work; throttled, stale or failed requests do not replace existing recovery links. Mutation/lifecycle/account locks are reacquired after verification and the original caller revision/current administrator role are rechecked. Query arguments are rejected. Replacement invalidates the prior link. `POST /api/openservice/users/{user_id}/recovery/revoke` accepts an empty object and returns `{"result":{"revoked":true}}`; it is idempotent for an existing account. Both actions are available on the account-detail page with CSRF protection; issuance uses `operation=recovery`.

`GET /recover/{token}` displays a valid link; POST accepts `password` and the session CSRF token. New passwords must differ and contain 15–1024 Unicode code points. Success redirects to login and atomically replaces the credential, revokes every browser session and consumes the token. Old Basic credentials fail. Invalid/expired/consumed/revoked links return 400. Links last 15 minutes and bind both issuer and target security revisions; they cannot reactivate users or survive intervening access/security changes. Raw tokens are stored only as SHA-256 digests, excluded from event details, and shown once at issuance. Events are `account.recovery_issued`, `account.recovery_revoked` and `account.password_recovered`. This flow provides neither automated identity verification nor mail delivery; an administrator verifies the recipient through the agreed support process.

## Record visibility

Administrator-only PATCH `/api/openservice/access/{table}/{sys_id}` accepts exactly `{"visibility":"private","owner_id":"active-user-id"}` or `{"visibility":"workspace","owner_id":""}`. It returns visibility, owner_id and owner username; invalid input returns 400, unauthorized actors 403, unknown records 404. Record-detail pages offer the same CSRF-protected operation by username. Private records are available only to their selected user and administrators, subject to existing role mutation restrictions. Lists/counts/exports/audit/attachments use the same visibility filter; direct denied resources return 404. Deleted private-record audit remains restricted. Field policies and shared tenancy are separate capabilities; group visibility is described below.

## Group membership

Administrator-only GET `/api/openservice/groups/{group_id}/members` lists `user_id`, `name`, `role`, and numeric `active` for members of an existing `sys_user_group` record. PUT accepts exactly `{"user_id":"active-user-id"}`; DELETE `/api/openservice/groups/{group_id}/members/{user_id}` removes membership. Writes return the resulting roster with 200. Repeats are idempotent; invalid input/inactive additions return 400, unauthorized roles 403, and missing/wrong-table groups 404. Query arguments are rejected. Group record pages provide CSRF-protected add/remove controls. Membership does not change account roles; deactivation preserves it, group deletion removes it. Audit records effective changes only.

Group visibility extends the record policy endpoint: PATCH with exactly `{"visibility":"group","group_id":"existing-group-id"}`. Responses now include `group_id` (empty for workspace/private); `owner_id` and `owner` are empty for group policies. The record form selects an existing group. Group members retain their existing reader/agent action permissions. Membership removal is enforced on the next request, including existing sessions; deletion of the group denies all non-administrators until an administrator changes the policy. Groups do not inherit account roles, and field visibility remains unavailable.

## Authentication attempt limits

Browser `/login` and parsed Basic credentials share five failed attempts per case-sensitive username in a fixed five-minute window. Later attempts return 429 with `Retry-After: 300`; invalid credentials before that return the existing generic 401. Blocked attempts never extend the window. Expiry is automatic, successful authentication clears failures before the threshold, and active browser sessions are unaffected. Counters persist across restart and are capped at 4096; at capacity new unsuccessful identities receive 429, while valid unblocked credentials remain usable. No external/client-supplied IP header is trusted for this policy. Email enrollment, password-change confirmation and administrator-assisted recovery confirmation also use this shared limit. Successful parsed Basic authentication follows the existing reset policy before business routing; clients using Basic already supply the current secret to authenticate. Token redemption has a separate policy.

## Authentication event journal

Administrator or independently granted audit-viewer GET `/api/openservice/authentication-events` returns `result` in pages of up to 100 password-verification events; `/admin/authentication-events` provides the same view. Cursor/download arguments are described below. Fields are `event_id`, `occurred_at`, `user_id`, `user_name`, `identity_hash`, `mechanism` (`browser`/`basic`/`email-enroll`/`password-change`/`recovery-issue`) and `outcome` (`succeeded`/`failed`/`limited`). Unknown names have empty user fields and only a SHA-256 username fingerprint. The newest 10,000 events are retained. Events commit before business routing and persist even if authentication or the subsequent business request fails. Session reuse, malformed Basic headers and invalid CSRF are outside this journal. Email-enrollment, password-change and administrator-assisted recovery confirmations are recorded before business mutation. Credentials, cookies and tokens are never fields; no event modification/deletion API exists.

## Administrator account directory

GET `/api/openservice/users` is administrator-only. Optional `q` is a trimmed case-insensitive literal username substring of at most 80 Unicode code points (NUL rejected); `role` is empty/reader/agent/admin, `status` is empty/active/inactive, and `page` defaults to 1 (positive integer, at most six digits). Unknown or duplicate arguments, invalid filters and pages outside the filtered list return 400. The response has `result` (up to 25 sanitized accounts: user_id/name/role/numeric active), `total`, `page` and `pages`; empty results have one empty page. Existing POST creation is unchanged. `/admin/accounts` provides the same filters and preserves them in navigation and creation errors. These filters do not authorize non-administrators.

## Journal history and downloads

Both `/api/openservice/security-events` and `/api/openservice/authentication-events` now accept optional `before` (exclusive positive signed-64-bit sequence cursor) and `download=true|false` (default false). Responses remain `result` arrays of at most 100 events and add `next_before`; use a nonempty cursor as the next request's `before`. Empty means no older page at query time. Internal sequences are not added to event rows. `download=true` adds a fixed JSON attachment filename and returns the same selected page. Administrator HTML routes accept the same arguments and provide Older/Latest and Download this page links. Invalid/unknown/repeated arguments return 400. No all-history snapshot, external archive or additional retention is implied; the authentication journal still retains only its newest 10,000 events.

Invitation metadata additionally reports `invalidated` for an unexpired pending link whose issuer is missing, inactive, no longer admin or has changed authentication revision; `unavailable` means its username already has a local account. Expired takes precedence, while accepted/revoked remain terminal. These are derived display states, not new stored token states. Username conflicts also make public link GET/POST unavailable before password selection. Revocation accepts all unaccepted states; a fresh invitation can replace an issuer-invalidated link, while an existing account must be managed through account administration. Metadata still excludes token/hash material.


## Account group-access review and removal

Administrator-only GET `/api/openservice/users/{user_id}/memberships` returns `result` entries with `group_id` and `name`, ordered by group ID. It lists the account’s existing groups, including when the account is inactive. POST `/api/openservice/users/{user_id}/memberships/remove` requires an empty JSON object and returns `result: {removed_count, group_ids}`. It removes every membership atomically, preserving other users, account role/state and private ownership. Only effective changes emit `account.memberships_removed` in the account security journal. Repeated removal returns zero. Unknown accounts return 404, unauthorized roles 403, unexpected fields/query arguments 400 and unsupported methods 405. The account page provides the same list and CSRF-protected action. Current membership is enforced on subsequent record requests; reactivation does not restore memberships.


## Private-record access handover

Administrator-only POST `/api/openservice/users/{user_id}/private-records/transfer` accepts exactly `{"new_owner_id":"active-account-id"}`. The source may be inactive; the recipient must be a different existing active account. Success returns 200 with `result: {transferred_count, record_ids, new_owner_id}`; IDs are sorted. It transfers access ownership of live private records and their attachment access atomically, preserving original business fields, creators and history. It excludes workspace/group policies and already-deleted record audit tombstones; liveness is evaluated by the transfer statement, so a concurrent deletion may finish with the transferred policy. Effective transfers emit one account security event; repeats return zero. Invalid input/recipient/query arguments return 400, unknown source 404, unauthorized roles 403 and unsupported methods 405. The account page displays the live count and provides a CSRF-protected username-based action. This does not change account state, roles, group membership or business assignment fields. Subsequent requests use the new policy; already-running requests may finish.

## Configuration packages

Administrator `GET /api/openservice/configuration` exports current definitions and versions; `POST` previews by default, or atomically installs with `dry_run=false`. Definitions govern existing record API validation and workflows. See [the full configuration contract](configuration.md), including dependency checks, destination-version conflicts, typed string values, reference access, assignment eligibility and import limits.

## Typed numeric reports

Authenticated `GET /api/openservice/analytics/{table}?field=estimate` reports count, value count, sum, min, max and average over all authorized matching rows. Optional `group_by` and `q` select grouping and the existing encoded-query filter; `minimum` and `maximum` add exact inclusive numeric bounds. See [analytics](analytics.md) for numeric precision, blanks, empty selections and limits.

### Internal activity visibility

Local internal-note events are visible only to agents and administrators who can access the record. Readers receive ordinary record activity but no internal-note text in either record detail or `/audit`. This rule does not classify arbitrary imported fields, hide ordinary attachments or implement a full field ACL engine.

### Shared comments

Authenticated readers, requesters, agents and administrators may append comments to records they can see when the table's `comments` field rules let their role write it. `GET /api/openservice/comments/{table}/{sys_id}` returns `{result:[...]}` with the newest 100 comments in descending `entry_id` order. Each row has `entry_id`, `actor`, `created` (UTC) and `detail.body`. Internal notes are never returned. `POST` accepts exactly `{"body":"text"}`, strips surrounding whitespace, requires 1–65,536 Unicode code points and returns the created row under `result` with status 201. Unknown query parameters are rejected; other methods return 405. Missing/inaccessible records return 404. `GET` returns 403 when the caller's role cannot read the `comments` field, and `POST` returns 403 when it cannot write it.

The record page provides the same append-only journey. Browser mutations require CSRF; Basic authentication uses the existing API rules. Readers still cannot change record fields or add internal notes, and an agent outside the table's update policy cannot add internal notes. Shared means visible to accounts with record access, not anonymous/public internet access. Comments do not increment field revisions, send notifications or provide edit/delete, pagination or idempotency-key contracts.

### Inspect current mutation permissions

`GET /api/openservice/permissions/{table}/{sys_id}` reports the caller's current `role`, `record_id`, `update`, `delete` and per-field decisions under `result`. Each decision is `{"allowed":true|false,"reason":"allowed|account_role|record_roles|field_roles"}`. Account-level restrictions take precedence over table policy, then field policy. The record must already be visible; missing/inaccessible records return 404. No query parameters, subject impersonation, writes or record values are accepted/returned.

This reports mutation authorization. Workflow transitions, required/type checks, reference integrity, optimistic revisions and other business validation can still reject an otherwise authorized request. An unchanged restricted field may be submitted without changing its value. Reports confer no rights, and every mutation rechecks current policy.

### Assigned work during offboarding

Administrators can open an account's **View assigned work** link or `GET /api/openservice/users/{user_id}/assignments?page=1`. The API returns `{result:{account,records,page,pages,total}}`; each record contains only `sys_id`, `table`, `number`, `summary` and a decimal-string `revision`. Pages contain at most 25 rows, ordered by table then ID. `page` defaults to 1 and must be positive, at most six digits and within the result range (an empty list has one page). Other/duplicate query parameters fail with 400.

The directory scans installed `assignment.user_field` metadata across tables and matches stable account IDs, including inactive assignees. Arbitrary legacy text fields and private-access ownership are not treated as work assignments. Other roles receive 403; missing users receive 404. Reads do not reactivate users, alter assignments or change record visibility.

### Transfer selected assignments

`POST /api/openservice/users/{source_id}/assignments/transfer` is administrator-only and requires `{"new_owner_id":"32-character account ID","record_ids":["record ID"]}`, with optional `expected_revisions` described below. Unknown body properties are rejected. Select 1–100 unique IDs. The source account may be inactive; the replacement must be a different active agent/administrator and belong to each selected record's configured assignment group. Every record must still be assigned to the source.

The operation uses normal record-update validation and policies, increments record revisions, writes record audit events and one `account.assignments_transferred` security event. Any failure rolls back the entire batch. The 200 result reports `transferred_count`, `record_ids`, `new_owner_id`, `dry_run` and `expected_revisions`; malformed/ineligible input returns 400, policy denial 403, missing records/users 404, and changed/no-longer-assigned records 409. A repeated successful request therefore returns 409, not a second transfer.

Add `?dry_run=true` to validate the same batch through the same update policies, then roll back assignment, revision and audit-row changes. The reported count is the number that would transfer. Preview is repeatable and does not reserve eligibility; subsequent apply validates again. PostgreSQL sequence values may advance during rollback. Omit `dry_run` or use `false` to apply. Other/duplicate query parameters and non-boolean values are rejected.

To detect changes since review, provide `"expected_revisions":{"record ID":"0"}` with exactly one key per selected ID. Values must be canonical nonnegative decimal strings of at most 19 digits. Malformed/incomplete maps return 400; a stale revision returns 409 and rolls back the whole batch, including earlier record/audit changes. The result's `expected_revisions` contains the versions observed before any transfer, including for previews without preconditions. API clients can submit that map with the later apply request. Omitting the map preserves the prior API behavior, which checks current assignment/eligibility without comparing an earlier review. Revisions cover record updates; group, account and configuration policies are re-evaluated at apply time rather than pinned by these tokens.

The account assignment page offers checkboxes, preview, explicit transfer and a replacement username with CSRF protection. The browser always submits selected-record revisions and preserves them through preview. A changed record requires reloading and reviewing the current state. A successful preview retains the selection and username on the same page. No account is reactivated and no private/group visibility is changed; use the separate private-access handover when needed. No external notifications are sent.

## Connected migration administration

The administrator-only `/api/openservice/migrations` API creates plans and exposes checkpointed fetch, preview/apply, synchronization, private source archives and cutover verification. Source OAuth tokens are supplied with `X-Source-Token` on fetch requests and are not persisted. Cookie-authenticated writes require the usual CSRF header. See [the migration contract](migration.md) for request formats, limits, status transitions, permission/configuration exclusions and source qualification requirements.

## Verified account email and requester intake

See [delivery contracts](delivery.md) for email invitations, recovery and queue administration. `GET/POST /api/openservice/requests` and `/requests` provide the local intake flow. POST accepts only `short_description` and optional `description`, creates an `sc_request`, and binds it to the authenticated submitting account. Reader submission is denied; requesters cannot use generic record mutation APIs. GET returns at most 100 accessible requests. Requester ownership does not bypass private/group visibility. Requesters can add shared comments and download existing attachments on their accessible records; internal notes, upload, administration and other records remain inaccessible. There is no public/anonymous request intake or imported requester ownership mapping.

Field rules may include `read_roles`; see [configuration](configuration.md#field-read-roles). Raw source exports (`source=true`) require administrator access because unmapped original payloads are not governed by field definitions.

## Recovery-email enrollment

`GET/POST/DELETE /api/openservice/me/email` and the corresponding browser journey support first verified recovery-email enrollment for existing local accounts. See [inputs, responses, security boundaries and migration](email-enrollment.md). This is a local extension, not a ServiceNow API.

## Own authentication activity

Every active role can use `GET /api/openservice/me/authentication-events` or **Account security → My sign-in activity** (`/account/authentication-events`). The response contains `result` and `next_before`; each row contains only `event_id`, `occurred_at` (UTC), `mechanism` and `outcome`. Identity IDs/names/fingerprints, passwords, session values and other accounts' events are absent. Filtering uses the current stable user ID before selection and returns at most 100 retained events, newest allocation first.

Optional `before` is an event ID previously returned for this account; it anchors the next page internally without publishing global sequence counters. Foreign, unknown or expired cursors return 400; return to the latest page after retention removes an anchor. Duplicate or unsupported query parameters, including caller-selected identities, return 400. `download=true` on either route downloads that page as `my-authentication-events.json`; default/explicit `false` returns the usual API JSON or browser view. No snapshot/complete archive guarantee is made. The existing global 10,000-event retention cap applies, so older personal activity may disappear. Basic-authenticated reads record their own verification before selection; existing session reads do not. This is not a device/session inventory or IP-location tracker.

## Administrator password exclusions

`GET/POST /api/openservice/password-exclusions` and `DELETE /api/openservice/password-exclusions/{id}` manage a bounded custom policy. All password-setting paths share enforcement; existing credentials remain valid. See [inputs, limits, authorization and schema upgrade](password-exclusions.md).

## New-password length and compatibility

All newly set passwords (account creation, invitation acceptance, self-service change, recovery and missing-administrator bootstrap) use one 15–1024 Unicode-code-point rule. Existing credentials remain valid without rewriting hashes, and an unchanged existing administrator can restart with its previous bootstrap environment. New bootstrap credentials outside the bounds fail initialization transactionally. Browser controls allow up to 2048 UTF-16 units to accommodate 1024 supplementary characters; the server still rejects more than 1024 code points. No normalization or character-class composition rule is introduced. Custom exclusions continue to apply. This is a local security-policy change, not a vendor-default or full NIST conformance claim.

## Required credential replacement

Administrators can GET/POST `/api/openservice/users/{id}/require-password-change`; POST accepts an empty object and enforces replacement before ordinary browser/API access, including Basic-authenticated calls. The existing password-change endpoint and recovery can satisfy the requirement. See [behavior, allowed routes, audit and upgrade contract](required-password-change.md).

## API-only accounts

Administrator GET/POST `/api/openservice/users/{id}/access-mode` reads or sets strict boolean `api_only`. Changes revoke sessions/security links and audit before/after values; ordinary browser access is denied even with valid Basic credentials. API authorization and required password replacement still apply. The last active browser-enabled administrator is protected across mode, role and deactivation changes. See [contract and operational limits](api-only-accounts.md).

## Revision-bound staff reviews

See [assigned-review endpoints](approvals.md#http-contract). These record an authorized decision for one record/configuration revision; configured destination rules can require current peer approvals; decisions do not themselves execute the proposed state change. See [prerequisite enforcement](approvals.md#transition-prerequisites).

`GET /api/openservice/me/approvals` exposes the [personal assigned-review queue](approvals.md#personal-queue), with status filtering and current-account cursors.

POST `.../approvals/{approval_id}/withdraw` closes a pending review without deciding or executing it; see [withdrawal authorization and input contract](approvals.md#withdrawal).

Record approval GET responses include a current-executor `requirements` snapshot, `record_revision` and `schema_version`. Each destination reports `target_state`, `label`, `required`, `qualifying` and `approval_satisfied`; see [requirement semantics](approvals.md#current-requirement-snapshot). The snapshot does not authorize execution.

The existing record approval request POST accepts a fresh request after a previous attempt was withdrawn, preserving all history. Pending/approved/rejected duplicates still conflict. See [resubmission](approvals.md#resubmission-after-withdrawal).

## Readiness for deployment tooling

Public `GET /readyz` returns only `{"status":"ready"}` (200) or `{"status":"not_ready"}` (503). Ready means a database connection/query succeeds and the migration history contains exactly versions 1 through the version required by this application. Missing, future or noncontiguous history and SQL open/query/close failures report unavailable without database names, credentials or schema versions. The probe creates no session, ignores supplied authentication, permits no nonempty query string (400), and rejects non-GET methods (405). Responses are not cacheable.

Container and Compose health checks use `/readyz`; `/healthz` retains its earlier contract. Use this signal for traffic readiness, not as an automatic restart/liveness trigger during a database outage. It does not validate every schema object, delivery-worker health, SMTP reachability or high availability. Connection/query duration remains subject to the configured database/client timeouts and deployment probe timeout. A startup migration failure still prevents the application from starting.


## Own browser sessions

`GET /api/openservice/me/sessions` returns `{result:[{session_id,created_at,last_seen,expires_at,current}],truncated}`. Times are UTC ISO-8601 strings; the random public `session_id` is not a login credential. Only the authenticated account's currently eligible session entries appear, newest first (maximum 100); no parameters are accepted. `/account/sessions` provides the same inventory in the browser. Entries require the current account revision and 30-minute idle/eight-hour absolute lifetimes. Login replaces the old cookie's entry, logout removes it, and missing registration denies cookie authentication. Existing pre-upgrade browser sessions must sign in again. Basic API authentication neither creates a browser entry nor makes an unrelated browser entry current. Closed browsers or application-restart entries may remain visible until expiry; this registry does not restore servlet sessions.


`POST /api/openservice/me/sessions/{session_id}/revoke` accepts an empty JSON object and no query parameters. It returns `{result:{revoked:true,current:boolean}}`; the session must belong to the caller (otherwise 404, including repeated revocation). It removes only that session and writes an atomic security event. Current-cookie revocation invalidates the servlet session; Basic credentials are unchanged. The matching `/account/sessions/{session_id}/revoke` form requires CSRF and redirects to login for the current browser or back to the inventory for another. Cookie-authenticated mutations recheck registry membership/lifetimes under the business-write lock. This does not undo completed work or cancel an already-authorized external operation.


Browser sign-in enforces `MAX_BROWSER_SESSIONS` (default 10, range 1–100). The newly issued session always survives; the oldest excess entries for the same account revision are removed, with creation-time ties ordered by the public session ID. Removals and the `account.sessions_limited` count/maximum event commit with registration. Affected cookies fail subsequent authentication and the post-lock write check. Basic credentials are not browser sessions. The deployment default is read at startup; an account-specific override can replace it as described below. Role policies remain unsupported; no session-extension or multi-node availability claim is implied.


### Per-account Basic authentication

Administrator `GET /api/openservice/users/{user_id}/basic-auth` returns `{result:{allow_basic:true|false}}`. `POST` accepts exactly one boolean `allow_basic` and no query parameters. Missing accounts return 404; non-administrators are denied. The default is true for existing/new accounts. A changed value atomically records `account.basic_access_changed` and revokes browser sessions/security links; an unchanged value creates no event. The account detail form offers the same CSRF-protected operation.

A false value blocks HTTP Basic on all authenticated API/browser/export routes, including when the request also has a valid cookie. Browser form login and cookie-authenticated APIs remain available. Failures use generic invalid-credential responses and existing throttling. The ordinary controls reject API-only plus Basic-disabled (409) in either change direction, including concurrent changes. The explicit key-only conversion below is the supported exception: it atomically replaces credentials while blocking Basic. This is not endpoint authorization, OAuth, MFA or a global default-deny policy. Roles, field/record permissions, required password replacement and account status remain independently enforced.


### Administrator browser-session inventory

`GET /api/openservice/users/{user_id}/sessions` is administrator-only and accepts no query parameters. It returns `{account:{user_id,name,role,active},result:[{session_id,current,created_at,last_seen,expires_at}],truncated}`. Timestamps are UTC ISO strings. The current marker identifies the actual cookie, independently of an explicit administrator Basic header. Only the selected account's current, unexpired browser entries are listed; inactive/API-only accounts return an empty list. Newest 100 maximum. Missing accounts return 404; unsupported methods return 405. `/admin/accounts/{user_id}/sessions` renders the same inventory, linked from account details. This is read-only metadata, not proof of an open browser or distributed servlet continuity; hashes and credentials are excluded.


Administrator `POST /api/openservice/users/{user_id}/sessions/{session_id}/revoke` accepts exactly `{reason:string}` (1–500 Unicode code points, nonblank, no NUL; trimmed on storage), no query. It returns `{result:{revoked:true,current:boolean}}`. Missing/repeated or wrong-account sessions return 404. Removal and `account.session_ended_by_admin` audit commit together. The inventory page has a CSRF-protected form; ending the current cookie redirects to login, otherwise back to that account's inventory. Other sessions, credentials, account status and security links are unaffected. New sign-ins remain possible. This blocks future authentication and queued cookie writes at the existing transaction boundary; it does not undo completed work.


## Browser writes and Basic credentials

Every authenticated HTML mutation requires the same session-bound CSRF token, even with an Authorization header. Cookie-authenticated API mutations always require it. An API mutation carrying any `Origin`, `Referer` or `Sec-Fetch-Site` header requires it too, including empty or `null` values. No origin value creates a bypass.

Authenticated `GET /api/openservice/me/csrf` returns `{"result":{"csrf":"..."}}` with `Cache-Control: no-store`. Retain its session cookie and supply the token as `X-CSRF-Token` when writing. It accepts no query arguments; anonymous access returns 401 and unsupported methods return 405. It remains accessible to API-only accounts and accounts required to replace their password. Tokens from other cookies or before successful login rotation are rejected. The route grants no extra account or record permissions.

Native Basic API clients without browser metadata can continue to send `application/json` and `application/octet-stream` without a token. **Clients using a missing Content-Type, `text/plain`, `application/x-www-form-urlencoded` or `multipart/form-data` must now add `X-OpenService-API: true`, or provide a valid CSRF token and its cookie.** This includes native raw text and multipart attachment uploads. Content-Type parameters and case are normalized. The explicit API header cannot bypass browser metadata or cookie-authenticated CSRF checks. Failed checks return 403 before mutation.

This application enables no cross-origin credential sharing. A deployment must preserve browser metadata and must not add permissive credentialed CORS rules at its proxy. Browser custom headers and non-safelisted content types rely on preflight enforcement when no browser metadata is present. This is local hardening, not a ServiceNow token or CORS API implementation.


## Administrator termination of all account browser sessions

Administrator `POST /api/openservice/users/{user_id}/sessions/revoke` accepts exactly `{reason:string}` using the same nonblank, 1–500 Unicode code point, no-NUL reason rules as selected-session termination. It returns `200 {"result":{"removed_count":2,"current":false}}`. The count covers every stored browser registry entry for this account, including expired or stale revisions and entries outside the displayed page. Unknown accounts return 404; non-administrators 403; invalid body/query 400; unsupported methods 405. All browser writes require CSRF.

Deletion and one `account.all_sessions_ended_by_admin` security event commit atomically. The event records actor, target, count and trimmed reason. Repetition without intervening sessions returns zero and emits no duplicate event. Ending the actual requesting cookie invalidates it. The form on `/admin/accounts/{user_id}/sessions` posts to `/admin/accounts/{user_id}/sessions/revoke`, redirecting to login for the current browser or the account inventory otherwise.

Other accounts, passwords, Basic access, security revisions, recovery links and future sign-in remain unchanged. Existing cookies fail on subsequent requests, including queued mutations after the shared write lock; already-authorized work may finish. This registry-only action differs from the existing self-service security-revision revocation. It provides no SSO logout, account suspension or cancellation of external actions.


## Account-specific browser-session limits

Administrator GET/POST `/api/openservice/users/{user_id}/session-limit` reads or updates `{result:{maximum:0,effective_maximum:10}}`. POST requires exactly `{"maximum":<integer>}` from 0 through 100. Zero inherits `MAX_BROWSER_SESSIONS`; 1–100 is an account override. Zero does not mean unlimited or disabled access. Strings, fractions, booleans, null, extra/missing keys and out-of-range values return 400. Unknown accounts return 404, non-admins 403, anonymous access 401 and unsupported methods 405; query parameters are rejected.

The administrator's Browser sessions page shows both configured and effective limits and posts to `/admin/accounts/{user_id}/session-limit`. Form values must be canonical whole numbers, and CSRF is required. The owner’s My browser sessions page shows the effective maximum. Schema 23 initializes existing and new accounts to inherited policy, preserving previous limits. Effective changes emit `account.session_limit_changed` with before/after configured values; repeats do not emit an event. Policy persistence and audit are transactional.

A changed policy does not end existing sessions or change the account's security revision. The next successful sign-in reads the current policy after acquiring the shared write lock, retains that sign-in, and removes older excess sessions through the existing audited cap. Use the explicit end-session actions for immediate removal. Credentials, recovery links, role/state and other accounts are unchanged. Inherited defaults must agree across application instances. Role policies, unlimited exemptions and qualified distributed servlet sessions remain outside this slice; the numeric override is an OpenService contract, not a reproduction of the vendor's enable-by-user/role configuration.


## Administrator account sign-in history

Administrator GET `/api/openservice/users/{user_id}/authentication-events` returns `{account,result,next_before}`. The safe account projection identifies the selected account; each event contains only `event_id`, `occurred_at`, `mechanism` and `outcome`. The browser equivalent `/admin/accounts/{user_id}/authentication-events` is linked from account details. Current administrator authority is rechecked before reading. Non-admins cannot use these routes even for themselves; their existing `/account/authentication-events` remains available.

Pages contain up to 100 retained events for this account, newest first. Supply `before=<event_id>` from `next_before` to continue; the cursor must still exist and belong to the same account. Invalid, foreign, expired/deleted and repeated cursors return 400. `download=true` returns the same JSON page with attachment filename `account-authentication-events.json` from either route; `download=false` retains normal API/UI behavior. Unknown arguments/invalid flags return 400, unknown accounts 404, unsupported methods 405 and anonymous API access 401. Download never exports more than the current page.

The existing global retention of the newest 10,000 verification events still applies. Inactive accounts retain readable history. No credentials, cookie identifiers, identity fingerprints or unrelated accounts' events are exposed. The journal covers password verification, not all session activity, malformed authentication headers or rejected CSRF. Basic requests to these routes themselves create an administrator verification event. This is local investigation, not an immutable archive, security alerting or SIEM forwarding service.

## Scoped integration API keys

Administrators manage `/api/openservice/users/{user_id}/api-keys`: GET returns secret-free metadata; POST with `{"label":"Nightly report","table":"incident","days":30}` returns 201 and a one-time `result.token`, `key_id`, and Unix-millisecond `expires_at`. The account must be active, API-only, non-administrator and not awaiting password replacement. The label is 1–80 Unicode code points; days is an integer 1–90; a maximum of 20 retained keys includes expired entries. POST `.../api-keys/{key_id}/revoke` returns `result.revoked`, false for an already absent or other-account key. Unknown accounts return 404. Administrator UI: account details → Manage API keys.

Use `Authorization: Bearer <token>` over HTTPS. Read-only keys permit GET/HEAD `/api/now/table/{selected_table}` and `/api/now/table/{selected_table}/{sys_id}` are permitted. Existing account, table, record and field restrictions still apply. No query-string credentials, browser access, downloads, attachments, stats or configuration access. Read-only keys deny writes; the separate create/update key contract below is the only write-scope exception. Wrong operations return 403; malformed, expired, revoked or account-invalidated keys return 401. Keys survive app restart; changing an account's access revision invalidates them. Revocation does not cancel an already-running read. Lists include `expires_at_utc` for display; issued secrets and stored digests never appear in list or audit responses. Issuance/revocation are audited and transactional. This is an OpenService extension, not ServiceNow's native API-key/OAuth contract.

POST `/api/openservice/users/{user_id}/api-keys/{key_id}/rotate` returns 200 with a new one-time `result.token`, the same `key_id`, and unchanged `expires_at`. The matching administrator page offers **Rotate key**. Rotation immediately invalidates the former secret; update the integration after rotating. It preserves the key's label, table, creation time, account revision and expiry, and does not consume another key slot. Only currently valid keys can rotate: expired/revoked/foreign keys or changed/inactive accounts return 409; unknown accounts return 404. No grace period or automatic client update is provided. Repeating rotation replaces the secret again. The operation and audit are atomic; rollback retains the old credential.

### Suspend and resume integration keys

Administrator-only `POST /api/openservice/users/{user_id}/api-keys/{key_id}/state` accepts exactly `{"enabled":false}` or `{"enabled":true}` and returns `result.enabled`. Missing or foreign key returns 404; malformed input returns 400. HTML controls use the same account boundary and CSRF protection. Listing includes boolean `enabled`. Schema 25 enables existing keys by default. Suspended keys cannot authenticate or rotate. Resumption preserves the digest, table, expiry and account revision, so it cannot restore expired or otherwise invalidated access. Only actual state transitions create `account.api_key_state_changed` events; secrets are excluded. In-flight reads can finish.

### Revoke every API key for one account

Administrator-only `POST /api/openservice/users/{user_id}/api-keys/revoke` accepts exactly `{"reason":"Integration retired"}` (1–500 Unicode code points, nonblank, no NUL) and returns `result.removed_count`. It removes all retained keys for that account, including expired and suspended entries. Unknown account returns 404, invalid input 400, unauthorized access 401/403. Matching administrator form requires CSRF. Actual removal is audited atomically as `account.all_api_keys_revoked` with actor, target, trimmed reason and count. Repeats return zero without duplicate events. Other accounts and the target's account/password/session state are unchanged. Reads already running may finish.

### Convert an integration account to API keys only

Administrator-only `POST /api/openservice/users/{user_id}/api-keys/key-only` accepts the normal issuance body (`label`, `table`, integer `days`) and returns 201 with a replacement one-time secret. The account must already be active, API-only, non-admin and free of password-replacement requirements. Atomically blocks Basic, advances the account access revision, revokes security links and all old keys, then issues one read-only key with the new revision. Invalid input/state rolls back everything. The UI button shares the issuance settings and CSRF boundary. Repeats replace all keys again; audit action `account.api_key_only_enabled` records key ID and removed count without secrets. An administrator can restore Basic through the existing account control, which also invalidates current keys. This action does not delete the password or configure clients.

### Scoped API keys for record creation and updates

Administrator-only `POST /api/openservice/users/{user_id}/api-keys/write` accepts the normal issuance body and returns 201 with a one-time secret plus `access:read_create_update`. Target must be an eligible API-only agent; reader/requester/admin targets are rejected (409). Schema 26 defaults all existing keys to read-only. Create/update keys support GET/HEAD on their unversioned table collection/records, POST on the collection, and PATCH/PUT on records. They cannot DELETE or use other endpoints/versioned aliases. Every current record/field/workflow rule remains enforced. Mutation authorization rechecks the key after acquiring the write lock. Lists display `access` as Read only or Read, create and update. Rotation preserves scope; key-only conversion still issues read-only keys. UI provides an explicit Issue create/update key button. Framework OPTIONS responses are empty transport metadata, not authenticated data or CORS permission. Browser-originated writes require the existing CSRF boundary.

### Per-key successful-request activity

The administrator key list now includes `use_count`, `last_used_at` (Unix milliseconds; zero means no recorded use) and `last_used_at_utc` (UTC timestamp or Never). Schema 27 initializes existing credentials to zero rather than inventing history. Successful authenticated Table API responses increment the stable key ID once in the request transaction; failed requests, public health calls, and framework OPTIONS are excluded. Last-used does not move backwards. Rotation retains counts, including already-authorized in-flight reads; deleting a key removes its metadata and later completions cannot recreate it. Lists/UI remain administrator-only and contain no request content or secrets. This is bounded activity metadata, not general API analytics, failure tracking or delivery confirmation.

### Remove expired credentials without disrupting active integrations

Administrator-only `POST /api/openservice/users/{user_id}/api-keys/cleanup` accepts exactly `{"reason":"Routine cleanup"}` using the shared nonblank 1–500-code-point reason contract and returns `200 {"result":{"removed_count":N}}`. It deletes only that account's keys expired at or before the action cutoff, including their activity metadata. Suspended but unexpired keys are preserved. Positive deletions create `account.expired_api_keys_removed` audit events with actual count, trimmed reason and cutoff; no-op cleanup returns zero without another event. UI equivalent `/admin/accounts/{user_id}/api-keys/cleanup` requires CSRF and redirects to the list. The page explains permanent metadata removal. Existing audit remains. No automatic cleanup or seven-day retention policy is enabled.

### Shorten an existing key lifetime without extending access

Administrator-only `POST /api/openservice/users/{user_id}/api-keys/expiry` accepts exactly `{"key_id":"32-lowercase-hex","hours":24}`. Hours must be a JSON integer from 1 to 2160. Returns `200 {"result":{"key_id":"...","expires_at":123}}` with Unix milliseconds. The new expiry is the action time plus the requested hours and must precede the stored deadline, otherwise 409. Unknown/foreign key IDs return 404; malformed input returns 400. Suspended credentials retain their state; expired keys cannot be revived. Actual changes audit key ID and before/after deadlines without secrets. The CSRF-protected UI equivalent `/admin/accounts/{user_id}/api-keys/expiry` redirects to the list.

The expiry selector displays each label with its non-secret key ID so duplicate labels remain distinguishable.

### Explain effective credential eligibility to administrators

Administrator key-list responses now include `credential_status`: Expired, Suspended, Account inactive, Browser account, Administrator account, Password change required, Account changed, or Eligible, in that priority order. It is computed from current persisted account/key state at list time; `enabled` remains the independent switch. Account authentication revisions are used internally and omitted from responses. Eligible is not a permission grant or a guarantee for a subsequent request. The UI explains this scope and shows effective status alongside the switch.

### Administrator diagnosis of another account's record permissions

Administrator-only `GET /api/openservice/users/{user_id}/permissions?table=incident&record_id=<32-lowercase-hex>` returns `result` containing account_id, table, record_id, read:{allowed,reason}, and permissions. The latter matches the existing self-inspection shape only when the active subject can see the record; otherwise it is empty. Read reasons are allowed, account_inactive or record_visibility. Unknown accounts/records or a mismatched table return 404; unsupported/malformed/duplicate parameters return 400. No record values, hidden-field metadata or credentials are returned. `GET /admin/accounts/{user_id}/permissions` provides the form and is linked from account administration. Evaluation is observational; authentication/password-change/channel rules, payload validation, transitions and approvals remain separate.

### Reduce existing integration keys to read-only

POST `/api/openservice/users/{user_id}/api-keys/read-only` accepts exactly `key_id` (32 lowercase hexadecimal characters) and `reason` (nonblank, at most 500 Unicode code points, no NUL). Returns `result: {key_id, access: "read_only", changed}`. Administrator-only; foreign/missing key 404, invalid input 400, unauthorized 401/403. The matching administrator form is CSRF-protected. Only `can_write` changes; the transaction audits an actual transition. Repeats return changed=false. This never renews or resumes a key, changes its table or bypasses account policy. Mutations waiting on the PostgreSQL application lock recheck the reduced scope before changing records.

### Search and page through every retained invitation

GET `/api/openservice/invitation-directory` accepts only `q` (literal username substring, trimmed, at most 80 Unicode code points, no NUL), `role` (empty or a local role) and `page` (positive integer, at most six digits; default 1). Administrator-only, 25 results per page, sequence descending. Returns `result` containing invitations, total, page, pages, search and filterRole. Empty results have one empty page; out-of-range/invalid/duplicate/unknown parameters return 400. `/admin/invitation-directory` provides the same filters and existing CSRF-protected revocation. Original `/api/openservice/invitations` remains latest-100 without query filters.

### Audit invitation issuance, replacement and revocation

Existing invitation issue/revoke endpoints keep their response shapes. Successful issuance now records `invitation.issued`; each actual revocation, explicit or caused by replacement, records `invitation.revoked`. Both use the existing administrator-only security journal and page download. Actor is the acting administrator; target account is the original issuing administrator (the invitee might not yet have an account). Details contain only invite_id, invited_username and invited_role. Repeated revocation records no additional event. State and events commit/rollback together.

If the issuing account was removed outside the normal deactivation workflow, its stable ID remains in the event and its unavailable name is labelled `Removed account`; invitation revocation still succeeds.

### Find accounts by browser and Basic authentication policy

GET `/api/openservice/users` and `/admin/accounts` additionally accept `channel` (empty/browser/api) and `basic` (empty/allowed/blocked). Filters combine with q/role/status/page. Sanitized result rows additionally include numeric `api_only` and `allow_basic` flags (0/1), consistent with existing active. Invalid/repeated parameters return 400. Administrator-only; no passwords, hashes, email or tokens are exposed. Flags describe configured policy only; account activation, reset and credential conditions still govern access.

### Browse and download security changes for one account

GET `/api/openservice/users/{id}/security-events` or `/admin/accounts/{id}/security-events` accepts only before (32 lowercase hex event ID belonging to this target) and download=true/false. Administrator-only; unknown account 404, invalid/foreign/unavailable cursor or unknown/repeated parameters 400. Returns account, result (up to 100 target-account events newest-first) and next_before. Download exports the same page as JSON with fixed attachment filename; it does not export the entire history. Events identify actor and target with sanitized detail; no new authentication secrets are exposed. New arrivals do not shift an already-issued cursor.

### Rename integration keys without changing their authority

POST `/api/openservice/users/{id}/api-keys/label` (or matching admin form) accepts exactly key_id and label. Administrator-only; label must be a nonblank NUL-free string of at most 80 Unicode codepoints. Returns result with key_id, label and changed. Foreign/missing key or account 404; invalid body 400; GET 405. A label change preserves all credential and account authority and records account.api_key_labeled with key ID only. Repeating the same label changes nothing. The same label validation applies to issuance.

### Filter invitations by current acceptance availability

GET `/api/openservice/invitation-directory` and `/admin/invitation-directory` additionally accept state, empty or pending/expired/invalidated/unavailable/revoked/accepted. The filter combines with q/role/page before totals and 25-row pages. Unknown/repeated values return 400. Computed availability uses a single observation time per request; acceptance still revalidates at submission. No tokens, emails or recipient secrets are returned.

### Include group membership changes in account security history

Existing PUT `/api/openservice/groups/{group}/members` and DELETE `.../members/{user}` plus browser actions now record account.group_membership_added/removed in the affected account security journal when membership actually changes. Detail contains only group_id. Existing group audit and response shapes remain unchanged. Repeated actions emit no additional event; failures/rollbacks emit none. Bulk removal retains its separate account.memberships_removed summary. Group deletion does not yet generate per-account removal events.

### Compare two accounts’ current record permissions

GET `/api/openservice/users/{id}/permission-comparison` or matching `/admin/accounts/{id}/permission-comparison` takes exactly table, record_id and with (exact second username, 1–80 ASCII letters/digits). Administrator-only; invalid/repeated parameters 400, absent account/record 404, POST 405; HEAD follows GET authorization. API result contains subjects: two entries with sanitized account and diagnosis. Each diagnosis uses the same existing evaluator; hidden fields and record values are absent. The same account can be compared with itself. UI may initially open without query to show the form. Policy results do not establish login eligibility or guarantee workflow/validation acceptance.

## AI product direction

Requirement added 2026-11-16: OpenService must become fully AI enabled, agentic and conversational across its core journeys. The [AI capability and acceptance guide](ai-capabilities.md) defines the required work and evidence. This direction does not change the implementation scope or historical validation results recorded above.
