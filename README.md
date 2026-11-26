# OpenService

OpenService is an Apache-2.0 service desk that teams run on their own infrastructure with Docker. Employees can report incidents, follow public replies, request a laptop and see its fulfillment outcome. Technicians work incidents and requests in native queues. Administrators manage access, email and backups.

**[Download the 0.2.0-beta.1 Docker release](https://github.com/opensoft-ge/OpenService/releases/tag/v0.2.0-beta.1)** · [Self-hosting, HTTPS, email, backup and upgrade](docs/self-hosting.md)

OpenService is an independent project, not affiliated with, sponsored by or endorsed by ServiceNow. ServiceNow is a trademark of its respective owner. See [migration support and limits](docs/migration.md), [provenance evidence](docs/provenance.md) and [third-party notices](THIRD_PARTY_NOTICES.md).

The beta supports one self-hosted desk. Validate your own SMTP delivery, HTTPS endpoint and recovery procedure before inviting staff. The [roadmap](docs/roadmap.md) records additional enterprise and industry capabilities with their qualification limits.

The completed [50-round feature report](docs/auto50-2026-11-18.md) records all new journeys, exact test/coverage results and remaining gaps across HR, field service, assets, security, portfolio management, integrations and AI agents. All seven areas remain partial. Earlier batch evidence retains its original scope. See [platform operations](docs/platform-operations.md) for native API contracts and operator recovery steps.

## Screenshots

Captured from the Java application in automated Chromium tests with synthetic evaluation data. These are working screens, not design mockups.

### Workspace overview

![OpenService workspace with incident records, service metrics and migration access](assets/screenshots/workspace.png)

<details>
<summary>Record details and activity history</summary>

![Incident form with state transitions, activity notes and attachments](assets/screenshots/record.png)

</details>

<details>
<summary>Migration studio and dry-run report</summary>

![Migration studio showing a file-import workflow and a successful dry-run report](assets/screenshots/migration.png)

</details>

<details>
<summary>Administrator account onboarding</summary>

![Administrator account list, create-account form and role guidance](assets/screenshots/accounts.png)

</details>

<details>
<summary>Mobile workspace</summary>

<img src="assets/screenshots/mobile.png" alt="OpenService workspace on a narrow mobile viewport" width="390">

</details>

## Run locally

Download the Compose bundle, checksums and image archive for your Docker host from the [public release](https://github.com/opensoft-ge/OpenService/releases/tag/v0.2.0-beta.1). Verify the checksums. Load the images with `docker load -i openservice-images-linux-amd64.tar.gz` (choose `arm64` on ARM). Extract the Compose bundle. With Docker Engine and Docker Compose 2.24.4 or later, run from that directory:

```sh
docker run --rm --user "$(id -u):$(id -g)" -v "$PWD:/setup" -w /setup ghcr.io/opensoft-ge/openservice:0.2.0-beta.1 setup
docker compose up -d --wait
```

Open **http://localhost:8090**. Sign in as **admin**, using `ADMIN_PASSWORD` from the generated `.env` file. The file is ignored by Git, created with private permissions, and never overwritten by the setup helper. PostgreSQL has no host port; the application binds to loopback only. Changing `ADMIN_PASSWORD` after initialization does not reset the existing database user's password. New passwords, including first administrator setup, require 15–1024 Unicode characters; existing credentials remain usable until changed.

`docker compose down` preserves records. The named `database` volume stores records, audit events, attachment bytes and original migration payloads. Do not use `down -v` unless you intend to erase this local data. Back up PostgreSQL before upgrades.

For a first review with colleagues, follow the [evaluation walkthrough](docs/evaluation.md). Administrators can now open **Accounts** to create individual agent and reader logins directly in the browser.

## What works

A desk can give employees time to review a resolution, close eligible incidents automatically, and route a follow-up if the problem returns. [Incident closure setup and walkthrough](docs/incident-closure.md)

The [problem response guide](docs/problem-response.md) covers delivering a workaround to incident desks, assigning required recovery work and publishing a reviewed known error.

The [current parity assessment](docs/parity-remediation.md) includes the 151-product scorecard, new insurance, store and safety workflows, software license metrics, unattended permit workers, and the measured search and monitoring results.

The [industry and qualification guide](docs/qualification-and-service-quality.md) covers bank disputes, equipment readiness, public permits, attended case entry, governed data products, user-based licensing and provider audit evidence. It includes the [measured search and monitoring results](docs/qualification-quality-results.json).

- Incident, problem, change, request, configuration-item, knowledge and group workspaces.
- Create/edit forms, summary search, pagination, record details and responsive navigation.
- State transitions and administrator approval/rejection for changes, enforced in the API as well as the UI.
- Administrator-only account creation and paginated account lists in the browser; administrator, agent, reader and requester roles, stable identities, password hashes, revocable sessions, CSRF protection and authenticated Basic API access. [Browser writes and native upload clients](docs/api.md#browser-writes-and-basic-credentials) have explicit token/header requirements. Administrators can change roles and deactivate/reactivate accounts with last-active-administrator protection.
- Recipient-set passwords through one-time emailed invitations with address verification; verified-email and administrator-assisted recovery; bounded browser-session lifetime and administrator-only lifecycle security events. See [delivery setup and limits](docs/delivery.md).
- Requester intake and own-request visibility, shared comments separated from internal notes, and configured field-read policies enforced on forms, APIs, queries, exports and reports.
- Activity notes, persistent attachments with binary/multipart upload, metadata/list/download and administrator deletion APIs, audit events and JSON export.
- A shared schema registry used by validation, API services and generated forms.
- A bounded Table API subset: CRUD on unversioned/v1/v2 routes, selected encoded-query operators, sorting, field projection, pagination, optional Link suppression and reads without total-count queries.
- JSON/CSV migration with dry runs, all-or-nothing validation, existing-record skipping, retained IDs and source-payload export.
- Cloud-specific Terraform foundations for AWS, GCP and Azure, backed by managed PostgreSQL.

This is an independently implemented **foundation**, not a full ServiceNow replacement. Built-in records retain mostly string fields; configurable tables support typed fields, references and assignment validation. Group memberships and record visibility are enforced, but inherited roles and multi-organization isolation remain open. Problem/change/request state values are OpenService defaults. Knowledge is plain text; there is no public portal. Read the [compatibility ledger](docs/servicenow-compatibility.md) before integrating existing clients.

## API example

Use your configured password when curl prompts; do not put passwords into shell history.

```bash
curl -u admin http://localhost:8090/api/now/table/incident \
  -H 'Content-Type: application/json' \
  -d '{"short_description":"Remote access unavailable","priority":"2"}'

curl -u admin --get http://localhost:8090/api/now/table/incident \
  --data-urlencode 'sysparm_query=priority=2^ORDERBYDESCsys_created_on' \
  --data-urlencode 'sysparm_fields=sys_id,number,short_description'
```

See [API scope](docs/api.md), [migration guide](docs/migration.md), [architecture](docs/architecture.md) and [Terraform deployments](terraform/README.md).

## Development and verification

Source builds use Eclipse Temurin 27.0.1.1+4, Spring Boot 4.2.0 and the Maven wrapper. Set `JAVA_HOME` to the patched JDK before running the wrapper. Operators use the published Docker image.

```bash
sh scripts/install-browser.sh
sh scripts/verify.sh
```

The full gate also requires Node.js 24 for the development-only Chromium coverage converter. Java and Spring Boot remain the application runtime; Node.js is not included in the application image.

The clean Maven build runs the API acceptance and workflow suites against both SQLite and a disposable PostgreSQL 17 Docker container, plus a Java Playwright Chromium journey at laptop, desktop and mobile sizes. It creates no records in an existing demo database. Docker must be running and Chromium installed; missing infrastructure fails the checks instead of skipping them.

JaCoCo requires **100% executable-line, branch and method coverage** across every production Java class, including credential setup, without exclusions. Exact line, method and branch counts are recorded in [validation](docs/validation.md). Reports are generated at `target/site/jacoco/` and `target/surefire-reports/`. Browser screenshots are in `target/browser-artifacts/`; reviewed copies are in `assets/screenshots/`.

For a local JAR, configure `DATABASE_URL`, `SECRET_KEY`, `ADMIN_PASSWORD`, `COOKIE_SECURE=false` (loopback HTTP only) and optionally `PORT`, then run `java -jar target/openservice-0.2.0-beta.1.jar`. PostgreSQL and SQLite are supported. Use HTTPS and secure cookies for any shared deployment.

`MAX_BROWSER_SESSIONS` controls the default per-account browser limit (default `10`, valid integers `1`–`100`). Set it in the private Compose `.env` or the JAR environment and restart the application. Each successful sign-in keeps the new session and the newest remaining sessions, ending the oldest excess entries atomically; the account page shows the limit. Basic API credentials are unaffected. Use the same value for every application instance; clustered operation remains unqualified. Changes take effect at sign-in, not through a background sweep. Invalid values prevent startup. Administrators can set a persistent [account-specific override](docs/api.md#account-specific-browser-session-limits) from the account’s Browser sessions page.


Terraform is unchanged by this migration; its separate provider validation and mock-plan commands remain in [the deployment guide](terraform/README.md). No cloud resources were provisioned.

## Operational scope

Cloud configurations provide HTTPS; secure cookies are enabled outside the loopback Docker demo. Each deployment starts with a single application instance with embedded Tomcat. PostgreSQL locks protect record updates; optional `If-Match` revisions prevent lost updates. Startup applies ordered transactional upgrades with a migration journal and serialized schema changes. Follow the [upgrade procedure](docs/platform-foundations.md#ordered-database-upgrades-adopt-02-os-026), using a database backup and planned downtime; rolling upgrades and production recovery targets remain unverified. Disposable same-version and prior-image upgrade/restore evidence is recorded in the latest platform report.

Explicit-account OIDC sign-in, opt-in TOTP/recovery and optional shared browser sessions now have tested native journeys. Broader federation, required factors/passkeys, inherited roles, multi-organization isolation, attachment malware scanning, isolated business-rule scripts and production high availability remain incomplete. Local account controls, field-read policies, durable account email and bounded business-notification/connector/migration-checkpoint workers are implemented. The [enterprise implementation pass](docs/enterprise-pass-2026-11-18.md) adds bounded workflows across all seven enterprise priority areas. The [50-round feature report](docs/auto50-2026-11-18.md) records identity, workflow, knowledge, reporting, AI and business-module additions; the [operations runbook](docs/platform-operations.md) explains enablement, failure handling and shared-deployment gates. See the [self-hosting guide](docs/self-hosting.md) for the supported service desk deployment and operator acceptance checks. Licensed under the [Apache License 2.0](LICENSE). Earlier MIT notices are preserved; see [third-party and prior-licence notices](THIRD_PARTY_NOTICES.md).

## Count aggregates

The read-only `/api/now/stats/{table}` subset now supports filtered counts, grouping and aggregate ordering over the complete selection. Table and Aggregate APIs both support bounded `IN` and `NOT IN` membership filters. See [API details](docs/api.md) and [validation results](docs/validation.md).

Reusable typed tables, workflow policies and atomic configuration promotion are available in the [configuration workspace](docs/configuration.md), with an [installable service operations example](examples/service-operations.configuration.json). The [ten-area parity baseline](docs/roadmap.md#reusable-parity-baseline--refreshed-18-november-2026) tracks remaining work.

[Numeric analytics](docs/analytics.md) is available from each workspace for configured integer/decimal fields.

A [disposable PostgreSQL restore drill](docs/recovery.md) verifies configuration, data, attachments, credentials and record-access controls in a fresh database.

## Contributing

Contributions are welcome. See [CONTRIBUTING.md](CONTRIBUTING.md) for setup, validation and contribution terms.

## Product experience

See the [professional appearance and dark-mode requirements](docs/product-experience.md), including current implementation status and browser-release acceptance criteria.

Deployment tooling can use stateless `GET /readyz` for database/migration readiness (200/503). Container and Compose health checks use this route. See [probe contract](docs/api.md#readiness-for-deployment-tooling), [20-cycle evidence](docs/paired-cycles-2026-11-15.md) and [current local qualification](docs/platform-expansion-2026-11-16.md#research-and-validation).

## AI product direction

Requirement added 2026-11-16: OpenService must become fully AI enabled, agentic and conversational across its core journeys. The [AI capability and acceptance guide](docs/ai-capabilities.md) defines the required work and evidence. This direction does not change the implementation scope or historical validation results recorded above.
