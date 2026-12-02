# Answering the service desk by email

An employee who reported a problem can choose to receive desk questions and resolutions by email. Replying to the question puts the incident back to work under the same number. A reply with "Please reopen" in the subject reopens a resolved incident. For a closed incident, the same reply opens a linked follow-up report.

## Set it up

1. Configure outbound SMTP (`DELIVERY_ENABLED=true`, `MAIL_HOST`, `MAIL_FROM`, `PUBLIC_BASE_URL`) as described in the [self-hosting guide](self-hosting.md).
2. As an administrator, open **Inbound mail** and configure an active mailbox for the employees' email domain, with its API-only gateway account and scoped key. The mailbox address becomes the `Reply-To` of every incident email for that domain.
3. The employee verifies their email address in their profile, opens **Report a problem** and selects **Email me desk questions and resolutions**. The panel explains when email cannot be sent: an unverified address, or no active reply mailbox for that domain. Email stays off until the employee turns it on, including after an upgrade.

## Run the handoff

1. The employee reports a problem. A desk agent starts work and selects **Ask caller and put on hold** under **Related incidents**. The inbox notice is sent as before. While the employee may reply on the report, the delivery worker also emails the public question, a link to the report and a reference such as `[ref:3f…]` in the subject. Each reminder is emailed the same way.
2. The employee replies. The mail gateway authenticates the sender and posts the message to `POST /api/openservice/inbound-mail/{mailbox}` with the subject reference as `thread_id`. The reply becomes the employee's public reply, the incident returns to **In progress** and the current assignee receives the existing desk notice. A redelivered message (same `delivery_id`) returns `duplicate: true` and changes nothing.
3. When the desk resolves the incident, the employee receives a resolution email that includes the latest public desk update, if there is one. The email offers only the decisions the employee's portal receipt offers: the "Please reopen" instruction when the workflow lets the employee reopen, and the accept instruction when it lets them accept. A reply whose subject contains "Please reopen" (any case or spacing) reopens it; when reopening is not offered, it returns 409. Any other reply is added as a public comment.
4. After the employee accepts, or the closure policy closes the incident, a plain reply is rejected with HTTP 409. A "Please reopen" reply creates one linked follow-up report, carrying the original summary and the email text as details. Repeating it returns the same follow-up.

The response's `record` is the employee's public receipt for the incident that was acted on, never the desk record.

## Operate and recover

Messages are recorded when the question, reminder or resolution happens. The delivery worker turns them into durable outbox jobs and sends them. Immediately before transport, it checks again: the account is an active requester with a verified address and email still on, the report is still visible, and the domain still has an active mailbox. It also confirms the question is still unanswered and the receipt still lets the employee reply, or the incident still awaits the employee's decision with the same accept and reopen choices. Any change cancels the job (`LINK_UNAVAILABLE` in **Delivery queue**). A resolution job queued before the email recorded these choices is sent with both instructions only while the receipt still offers both. SMTP retries keep a stable `Message-ID`. Turning email off prevents new messages; it never replays notices that were skipped.

Inbound replies require the gateway's scoped key and the mailbox's sender domain. The sender must be the unique active, verified requester who owns the thread and reported the incident. Each action runs with that employee's current permissions and the same portal operations: reply, reopen or follow-up. A forged or foreign thread returns 404. The administrator's **Inbound mail** receipts show the incident each delivery acted on.

## Limits

ServiceNow Brazil matches replies by randomized watermark, reply prefix or record number. It also classifies forwards and maps the sender to the first active user with that address. OpenService has two deliberate differences:
- It requires one verified requester per address.
- A gateway that posts JSON passes the thread reference itself. A mail server can instead post the raw message, and OpenService then classifies replies, forwards, auto-replies and bounces itself, matching a reply to the desk's question by its reference or its `In-Reply-To` header. See [Raw inbound mail](raw-inbound-mail.md).

Email covers ordinary employee reports only. Major incidents, customer cases and requests keep their own channels. Configurable field copying for reopened closed incidents (`com.snc.incident.clone_fields_on_reopen`) and attachments in replies remain open. Sources: [incident release notes](https://www.servicenow.com/docs/r/release-notes/incident-management-rn.html), [reopening an incident](https://www.servicenow.com/docs/r/it-service-management/incident-management/reopening-incident.html), [inbound email actions](https://www.servicenow.com/docs/r/platform-administration/c_InboundEmailActions.html) and [inbound action processing](https://www.servicenow.com/docs/r/platform-administration/inbound-action-processing.html), Brazil, retrieved 2026-11-23 and 2026-11-26.

## Repeat the checks

```sh
npm ci --prefix tools/browser-coverage --ignore-scripts --no-audit --no-fund
./mvnw -B '-Dtest=WorkflowTest#incidentEmail*,PostgresWorkflowTest#incidentEmail*,BrowserTest#incidentEmailPreference,MigrationsTest#incidentEmailUpgradeStartsOptedOut' test
```

The HTTP journeys cover both databases. They exercise the question email, the emailed answer and redelivery, reopening, the closed-incident follow-up, opt-out, a domain without a mailbox, and five eligibility changes between queueing and transport. A forged thread is also covered, as are a full outbox that still sends queued jobs, overlapping queue transactions on PostgreSQL that keep one thread and one job, and inbound mail receipts that link each record on its own table. The Chromium journey toggles the preference by keyboard in both themes on desktop and mobile.

## Docker verification on 27 November 2026

A disposable Compose installation was built from the pinned Temurin 27.0.1.1+4 image and run on a fresh PostgreSQL volume, which migrated to schema 117. An SMTP sink captured the outbound mail. An employee opted in and reported a problem. A desk agent asked a question, and the employee received it with `Reply-To` set to the domain mailbox and a thread reference. The gateway posted the emailed answer, the application restarted, and the gateway posted the same delivery again. The incident returned to **In progress** with one reply, and the desk received one notice. The resolution email omitted the already-answered question. A `RE: Please reopen` reply returned the incident to **In progress**. A different sender on the same thread was refused. Both outbox jobs were delivered.

## Regression coverage

On 28 November 2026 the full suite passed 2,183 Java tests with no failures or skips, including 176 Chromium journeys and 180 migration cases. Across the nine production Java files the feature changed, JaCoCo covered 4,302 of 4,302 lines, 3,643 of 3,643 branches and 104 of 104 methods. The email service covered 94 of 94 lines, 62 of 62 branches and 12 of 12 methods. The application totals were 24,964 lines, 19,075 branches and 1,883 methods, with zero misses. The run also passed the JavaScript coverage gate and the repository's Python operator checks.
