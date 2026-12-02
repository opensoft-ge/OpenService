# Approval assistant

A reviewer can ask questions about one assigned approval, then record their own decision in the same conversation. The assistant answers from the review request and the record fields the reviewer may read, and suggests approve, reject or ask for more information. It cannot decide: the decision goes through the ordinary approval decision after the reviewer confirms the exact decision and comment.

## Ask about a review

1. Open **My approvals**. Each pending, current review has **Ask the assistant about** followed by its record number.
2. The page shows the review request (requester, proposed state, reason) and **What the assistant can see**: the readable record fields that the deployment allows for AI (`AI_ALLOWED_FIELDS`).
3. Type a question and choose **Preview what will be sent**. Nothing is sent yet. The page shows the exact text that will go to the provider: the review request (record, type, current and proposed state, reason), the fields, earlier questions and answers, and your question. The requester's name is not sent.
4. Tick **Send this question and review context to the configured provider** and choose **Ask the assistant**. The answer and its suggestion appear in the conversation with the model and prompt version.

A conversation holds at most six questions. A failed or invalid provider answer is kept as a failed turn that says nothing was decided; the last real suggestion stays visible.

## Record a decision

1. Under **Your decision**, choose Approve or Reject. A comment is required to reject.
2. Choose **Review decision**. The page restates the decision, the record and the proposed state.
3. Tick **Record this exact decision** and choose **Record decision**. If the record type requires reauthentication for this decision, enter your current password.

The decision is recorded in your name, exactly as on the record's reviews page, with the same audit event. The page then shows the recorded decision and whether it matched the assistant's suggestion. Sending the same confirmation again returns the same receipt. A different decision or comment after recording is refused.

A substitute with current approval coverage for the review can use the assistant in the same way. The conversation belongs to the person who started it.

## What is checked on every request

- The viewer is an active administrator or agent, assigned to the review or covering it today, and can read the record and write its state.
- The record and fields are read with the viewer's current access. If a field used earlier in the conversation is no longer readable, the conversation closes with 403 until it is deleted. The browser page that refuses it offers the delete form.
- Each provider call needs a fresh preview token bound to the exact content, the viewer's account authority, the provider settings and the feature flag. Tokens last ten minutes.
- A decision token is bound to the viewer, their account authority, the approval, the record revision, the configuration version, the decision and the comment.
- A changed record or configuration makes the proposal outdated: questions and decisions are refused with 409.

## Configure

| Setting | Purpose |
|---|---|
| `AI_ENABLED=true` and `AI_APPROVAL_ENABLED=true` | Both are required for questions and decisions on this page. With either off, the page explains that assistance is off and the record's reviews page still works. |
| `AI_CONNECTOR_ALIAS`, `AI_MODEL`, `CONNECTOR_ALLOWED_ORIGINS` | The existing provider connector, model and allowed origin. |
| `AI_ALLOWED_FIELDS` | Record fields that may be sent, default `short_description,description`. Only fields the reviewer can read are used. |

Limits: 2,000 characters per question and answer, 800 output tokens, 16,000 characters of context, 20 provider attempts per account per hour, six turns per conversation. Conversations are encrypted at rest and deleted 30 days after their last change, or when their owner's account is removed. The owner can delete a conversation at any time.

## API

| Method and path | Body | Result |
|---|---|---|
| `GET /api/openservice/me/approvals/{approval_id}/assistant` | none | Review, visible fields, turns, suggestion, state (`new`, `open`, `decided`), receipt, `enabled` |
| `POST` same path | `{"operation":"preview","question":...}` | The exact `external_content` and a `preview_token` |
| `POST` | `{"operation":"ask","question":...,"preview_token":...,"allow_external":true}` | The conversation with the new turn |
| `POST` | `{"operation":"review","decision":"approved" or "rejected","comment":...}` | `review` and an `action_token` |
| `POST` | `{"operation":"decide","decision":...,"comment":...,"action_token":...,"confirm":true}` plus `current_password` when required | The conversation with its `receipt` |
| `POST` | `{"operation":"delete","confirm":true}` | `{"deleted":true}` |

The browser page is `/account/approvals/{approval_id}/assistant`.

Status codes: 400 for invalid input, a forged token or missing confirmation; 401 without a session; 403 for non-staff accounts or revoked source fields; 404 when the approval is not assigned to or covered by the viewer, or its record is hidden; 409 for a decided or outdated review, an expired or changed token, or a different decision after recording; 429 when the hourly limit is reached; 503 when assistance or the connector is not configured.

Security events: `ai.approval_attempted` (approval and outcome) and `ai.approval_decided` (approval, decision, suggestion, whether it was followed). Neither contains question or answer text.

## Compatibility and open work

OS-AI-APR-01 follows the approver journey in Brazil Otto for Employee Experience (updated 10 September 2026, retrieved 1 December 2026): approvers check their approvals in a conversation, read a summary of the request and approve or reject in the chat. OpenService covers staff peer reviews on any record type with explicit preview and consent for each provider call and a confirmation bound to the decision. It does not list or filter approvals in the conversation ("Show me my approvals due today"), summarize automatically, or decide automatically from a policy document (Intelligent Approvals, community evidence only). Those are tracked as OS-AI-APR-02 and OS-AI-APR-03 in the [roadmap](roadmap.md). [Otto for Employee Experience](https://www.servicenow.com/docs/access?context=explore-now-assist-for-emp-exp&version=brazil&pubname=brazil-employee-service-management&ft:locale=en-US) · [Generative AI skills](https://www.servicenow.com/docs/r/intelligent-experiences/now-assist-skills/now-assist-skills.html)

## Verification on 1 December 2026

These counts were measured on `c4eafc5`. Later commits change them.

- `sh scripts/verify.sh`: 35 script tests passed; `./mvnw clean verify` ran 2,246 tests with 0 failures, errors or skips, including 662 SQLite and 662 PostgreSQL workflow tests and 181 Chromium journeys; JavaScript coverage at 100%.
- Repository JaCoCo: line 25,717/25,717, branch 19,715/19,715, method 1,955/1,955, class 363/363. Touched production files at 100% line, branch and method: `ApprovalAssistant.java` (181 lines, 94 branches, 15 methods), `WebController.java`, `Migrations.java` (schema 122) and `WorkWorker.java`.
- The three assistant acceptance tests fail on the code before this change (403 expected, 404 returned for the missing route).
- Docker walkthrough with PostgreSQL and a stub provider: other agents got 404, an employee 403 and an anonymous caller 401; a preview made no provider call and a forged consent token was refused; a provider outage left a failed turn with the approval still requested; after an application restart the conversation and its last suggestion remained; an unconfirmed or changed decision was refused; the confirmed rejection was stored once with one decision audit event, and a repeated confirmation returned the same receipt; hiding the record turned 200 into 404; no answer text was stored in plaintext.
