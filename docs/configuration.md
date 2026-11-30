# Reusable application configuration

Administrators can now define and promote tables, validation and state workflows through **Configuration** in the workspace navigation (`/admin/configuration`). Preview validates a package without saving it; install saves the complete package atomically. The same definitions immediately drive the existing workspaces, record forms, Table API, filtering, aggregate counts and migration paths. This is original OpenService behavior aligned with bounded ServiceNow capabilities; it is not ServiceNow update-set/XML, dictionary API or workflow-runtime compatibility.

Start with [the service operations package](../examples/service-operations.configuration.json). It defines reusable service cases, assets with dependency references, and a knowledge authoring lifecycle. Paste its JSON into the configuration workspace, preview, then install. New tables appear in navigation. Use synthetic data; existing M1–M3 adoption gates still apply.

## Package and revision contract

`GET /api/openservice/configuration` downloads `{ "format": "openservice.configuration.v1", "tables": { ... } }`. It includes current table definitions and integer versions, and contains no business records, users or credentials. Administrator access is required. `POST` accepts the same shape; `?dry_run=true` is the default. Use `?dry_run=false` to install. Unknown/repeated query parameters and unsupported package keys are rejected.

Packages contain 1–50 tables. New table names match `u_[a-z][a-z0-9_]{0,60}` and start at version 0. Existing tables require their **destination's current version**; successful installation increments it. Replaying a stale package returns 409. Export and reconcile the destination before promotion between environments: a source revision is not automatically a destination revision. Concurrent installs of the same version yield one success and one conflict. Preview reports proposed versions but changes neither configuration nor audit history. Installation records a security event with affected versions and, from schema 42 onward, a retained installation receipt. It does not reconstruct earlier history or automatically roll back business data.

Each definition has `version`, `label`, `prefix`, `fields`, `states` and `flow`; optional properties are `field_rules`, `transition_rules`, `record_roles` and `assignment`. `fields` maps safe lowercase identifiers to labels and must include `short_description`. There are at most 100 fields and 50 states; system fields and generated numbers are reserved. Removing existing fields is rejected. Existing records are validated before an altered definition can be installed. Dependent tables can appear in any order within one package. Missing dependencies or invalid persisted data reject the whole installation.

## Review configuration changes

Successful previews and installations include an additive `result.changes` array, in package table order. Each item has `table`, `kind` (`created`, `updated`, or `unchanged`) and `entries`. The browser shows the same comparison below the package form. Entries are ordered by sorted map keys and have:

- `path`: a JSON Pointer into the table definition, such as `/field_rules/quantity/read_roles`.
- `kind`: `added`, `removed`, or `changed`.
- `before_present` and `after_present`: distinguish an absent property from a present JSON null.
- `before` and `after`: original JSON values; the absent side is null.
- `before_text` and `after_text`: JSON representations for display, or `Not present` for an absent property. Render these as text, never HTML.

Existing nested objects are compared recursively; additions/removals of whole objects and ordered array changes are shown as complete values. The native `states` and `fields` objects also have meaningful key order: the first state is the initial state for new records, and field order controls the form layout. If either key sequence changes, its complete before/after object is shown in that order, including when all labels remain the same. Only the root automatic `version` is excluded from comparison. An unchanged definition has no entries, but installing it still increments its version under the existing contract.

Preview is advisory, not a stored approval or reservation. Editing the package after preview changes the proposed installation; install always revalidates against the current destination version and data. Successful installation reports the changes actually applied. Invalid packages return existing errors rather than a partial diff; neither failed installation nor preview retains configuration or installation audit changes. The comparison itself does not provide selective merging, permission-impact simulation or rollback. Successful installations also retain the receipt described below. [Acceptance and evidence](configuration-review-2026-11-17.md).

## Retained installation history

Select **Review installation history** from Configuration. Administrators can inspect and download the previous and promoted definitions, exact changes, resulting versions, installing account ID/name and installation time. Historical values do not change after later promotions or account renames. New tables have a present null value in the receipt's `before` map. Even an unchanged-definition install records its incremented version. The receipt ID is returned as `result.installation_id`; previews return null.

`GET /api/openservice/configuration/history` accepts only `offset` (0–1000000) and `limit` (1–100, default 100). It returns metadata in `result`, plus `total`, `offset`, `limit`, `previous_offset` and `next_offset` (-1 at the end of results or the supported offset range). Ordering uses descending UTC installation time and ID; pages reflect live retained history. `GET /api/openservice/configuration/history/{id}` returns the full receipt under `result`; append `/download` for an attachment response. Individual receipts accept no query parameters. Browser equivalents start at `/admin/configuration/history`.

History starts at schema 42 and only captures successful native package installations. Previews, rejected packages and rolled-back transactions leave no receipt. Old installations and direct database edits are not reconstructed. Receipts survive restart and ordinary database backup/restore, but are not independently signed, tamper-proof or a business-data rollback mechanism. No receipt-deletion or retention policy is implemented in this slice. Treat a downloaded receipt as historical evidence, not a directly installable package or a current authorization decision.

## Typed values and relationships

`field_rules` maps declared field names to rules. Every rule specifies a `type`, optional boolean `required` and optional `max_length` from 1–65536. Table API wire values remain strings:

| Type | Accepted nonblank values |
|---|---|
| `string` | Text, subject to length and required rules. |
| `integer` | Signed 64-bit integer text. |
| `decimal` | Decimal text with optional leading minus and fractional digits; no exponent, NaN or infinity. |
| `boolean` | `true` or `false`. |
| `date` | Valid ISO local date, such as `2026-11-14`. |
| `datetime` | An ISO instant accepted by Java `Instant.parse`, such as `2026-11-14T10:15:30Z`. |
| `choice` | One of the rule's explicit string `choices`. |
| `reference` | The ID of an existing record in the rule's `target` table that the acting user can access. |
| `account` | A stable ID of an active local account. |
| `email` | Bounded ASCII dot-atom address with a dotted domain; see the detailed syntax below. |
| `url` | Absolute HTTP(S) URL without embedded credentials; up to 2048 characters. |

Optional blank values represent no value. The existing nonblank summary, 65536-character wire-value bound, priority 1–5 and configured-state constraints still apply. Rules are enforced on create/update and on imports into versioned tables. Imports may load any declared state; they validate the destination state's required fields, but do not replay transition history. Target records must already exist before a referencing record is imported; forward references within a record import are not resolved. Existing unversioned tables retain their legacy import behavior until explicitly configured.

Typed references prevent deleting a record while another live record refers to it, including dependencies hidden from the deleting actor. The error does not reveal those records. Existing reference values are revalidated when their source record is saved; visibility and account-state changes can require an administrator to clear or reassign a stale reference. Existing free-text assignment fields are not silently converted.

`assignment: { "user_field": "assigned_to", "group_field": "assignment_group" }` requires an `account` field and a reference to `sys_user_group`. A nonempty assignee must be an active agent/administrator and a current member of the selected group. Unassigned intake is allowed. Membership removal and account deactivation do not automatically reassign existing work.

## Configurable workflow policies

`states` maps state IDs to labels; its first state is the creation state. A state field and a nonempty state model must occur together. `flow` maps source states to allowed target lists. `transition_rules` can restrict entry to a state to `roles` (`admin` and/or `agent`) and require populated `required_fields`. Required fields remain enforced on later edits in that state. Destination rules may also set integer `min_approvals` from 0–10 (default 0), requiring that many current independent staff decisions before entry. The initial state cannot require approvals. Optional boolean `reauthenticate` (default false) requires current local-password confirmation when an assigned reviewer records approval or rejection for that destination; it does not itself impose a minimum approval count. See [approval prerequisites and import boundaries](approvals.md#transition-prerequisites). Changes use existing record revision checks and audit history. Built-in change-request administrator approval restrictions remain enforced.

The example knowledge table provides draft/review/published/retired transitions. **Publication state does not change read visibility:** use the existing record-access controls; there is no public/requester knowledge portal in this slice. The example asset dependency is a validated relationship, not discovery, impact correlation or a complete CMDB. State-entry approval restrictions are not separate approval requests, delegations or quorum decisions.

## Operational and compatibility evidence

SQLite write transactions and a shared PostgreSQL advisory lock serialize HTTP mutations so configuration checks, reference writes and deletions cannot race each other. This favors correctness for the current single-organization deployment; throughput and distributed operation remain unverified. Package installation scans affected existing records; use a maintenance window for large configuration changes. Direct database writes are outside these guarantees.

Primary documentation consulted on 2026-11-14: Australia [data modelling](https://raw.githubusercontent.com/ServiceNow/ServiceNowDocs/australia/markdown/application-development/build-data-model.md), [data policies](https://raw.githubusercontent.com/ServiceNow/ServiceNowDocs/australia/markdown/platform-administration/c_DataPolicy.md), [assignment-group qualification](https://raw.githubusercontent.com/ServiceNow/ServiceNowDocs/australia/markdown/platform-administration/t_ExJSConstrainAssignmentGroupField.md), and [configuration publication](https://raw.githubusercontent.com/ServiceNow/ServiceNowDocs/australia/markdown/application-development/t_PublishApplicationsToAnUpdateSet.md). These establish capability counterparts, not identical local API semantics. Product/licence availability and licensed-instance conformance have not been independently tested.

State-entry `roles` apply to creation in the initial state as well as later state changes. Omitting `state` does not bypass its initial policy. Administrator migration imports remain the separately documented ingestion path.

### Field write roles

A field rule may include `write_roles`, a unique list containing `admin` and/or `agent`. Omission preserves existing mutation permissions; an empty list denies value changes by every role. For example, `{"type":"decimal","write_roles":["admin"]}` lets agents read a value but reserves changes for administrators. There is no implicit administrator override. Create, update, browser form and configured-table import paths enforce the policy. Import permission failures become row errors and preserve atomic import behavior.

Submitting the stored value unchanged is permitted, so full forms can save edits to other fields. Creation compares against the engine's initial blank/state/priority defaults; imports compare against blank values. Restricted form controls are read-only or disabled, but server checks remain authoritative. Write rules are separate from `read_roles` below. Field encryption and anonymization remain separate work.

### Table record operations

Optional `record_roles` maps `create`, `update` and `delete` to unique lists of `admin` and/or `agent`. Its `read` operation accepts the four existing roles and must retain `admin`; omitted read policy preserves prior visibility. Current table-read permission is cumulative with record visibility and field-read rules across records, queries, reports/exports, attachments, counts and navigation. Public knowledge snapshots use a separate explicit publication grant. Omitted operations preserve the existing role rules; empty lists deny that operation, including for administrators. These are additional restrictions: they cannot grant readers field mutations or grant agents deletion. For example, `{"create":["admin"],"update":["admin"],"delete":[]}` provides administrator-maintained records protected from deletion.

Server checks cover Table API create/update/delete, record forms and imports (`create` policy, including preview). The workspace and forms hide forbidden mutation controls; forged requests still fail with 403. Read visibility, comments, internal notes, attachments and membership administration retain their separate existing permissions. This policy controls record rows/fields, not all related resources or arbitrary ServiceNow ACL scripts.

### Field read roles

A field rule may include `read_roles`, a unique list of `admin`, `agent`, `reader`, and/or `requester`. Omission permits reading subject to record visibility; an empty list restricts reading to administrators. Administrators retain a deliberate read override for configuration and recovery. For example, `{"type":"decimal","read_roles":["admin"]}` hides a financial value from other roles. This differs from write roles, which have no administrator override.

The shared policy removes unreadable fields from rendered forms, dictionaries, Table API responses (including mutation responses), normal JSON exports and audit snapshots. Hidden fields cannot be used in encoded predicates, ordering, grouping or numeric reports. Nonadministrators also cannot submit hidden fields on creation or update, even with an unchanged value; this prevents no-op validation from becoming a value-guessing oracle. Summary search is denied if the summary field is unreadable. Counts apply the same record-access boundary. Original source exports remain administrator-only. The comments API, receipt, record timeline, collaboration view and audit view enforce current read permissions for their journal fields. Write restrictions on `comments` or `work_notes` apply when appending an entry. A reader may still follow journals they can read. Free-text comments/attachments are independent resources: field rules cannot redact a value someone manually copies into them. This is a local role policy, not scripted/dynamic ServiceNow field ACL or multi-tenant parity.

## AI product direction

Requirement added 2026-11-16: OpenService must become fully AI enabled, agentic and conversational across its core journeys. The [AI capability and acceptance guide](ai-capabilities.md) defines the required work and evidence. This direction does not change the implementation scope or historical validation results recorded above.

## Email and URL fields

Use `{"type":"email"}` or `{"type":"url"}` in a field rule. The normal `required`, `max_length`, `read_roles` and `write_roles` rules remain available. Optional blank values follow the existing field contract; required fields cannot be blank. Values remain strings with their original spelling, including email case and URL escaping. Validation is shared by forms, APIs, imports and schema promotion over existing records.

Email syntax is deliberately bounded: ASCII dot-atom local parts of 1–64 characters, DNS-style dotted labels up to 63 characters, an alphabetic 2–63-character final label, and at most 254 characters overall. Quoted local parts, display names, Unicode/EAI addresses and domain literals are unsupported. This validates syntax only and neither sends email nor establishes ownership or deliverability.

URLs must be absolute HTTP or HTTPS URLs with a parseable host, no embedded username/password, optional ports 1–65535, and at most 2048 characters. Loopback/private hosts can be stored because this field never fetches a URL. Values appear as URL inputs, not automatically followed links. This does not classify a website as safe or replace outbound-connector restrictions. Use punycode for international hostnames; URI-valid path/query/fragment text is preserved.
