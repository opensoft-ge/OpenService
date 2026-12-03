# Raw inbound mail

Your mail server can hand each message for an inbound mailbox straight to OpenService, exactly as it arrived. OpenService reads the message itself: it finds the thread a reply belongs to, opens a forward as new work, drops the quoted history, and ignores out-of-office replies, bounces and loops. A gateway no longer has to parse mail into JSON first.

## Set it up

1. Configure the mailbox under **Inbound email** as before: its address, the allowed sender domain and the API-only gateway account with an expiring `sc_request` write key.
2. Enter **Receiving server identifier for raw mail**: the authserv-id that your receiving mail server writes at the start of its `Authentication-Results` header, for example `mx.example.test`. The server must remove any `Authentication-Results` header with that identifier that arrives from outside, as RFC 8601 requires.
3. Have the mail server post each message to `POST /api/openservice/inbound-mail/{mailbox_id}/raw` with `Content-Type: message/rfc822`, the message bytes as the body and the gateway key as `Authorization: Bearer`. For example, a Postfix pipe or a sieve script can run `curl --data-binary @- -H 'Content-Type: message/rfc822' -H "Authorization: Bearer $KEY" "$URL"`.

Leave the identifier empty to keep accepting only the existing gateway JSON. The raw endpoint then answers 409.

## What happens to a message

The sender is trusted only when the topmost `Authentication-Results` header comes from the configured server and reports `dmarc=pass` for the From domain. A From header on its own never grants anything, and neither does an `Authentication-Results` header lower in the message. The sender must then be the one active, verified requester with that address in the mailbox's sender domain. Each action runs with that employee's current permissions.

Messages are checked in this order:

1. **Ignored**, with a recorded reason, if any of these apply:

   | Reason | When |
   |---|---|
   | `loop` | The message comes from the mailbox address, or carries one of OpenService's own Message-IDs. |
   | `auto_submitted` | It has an `Auto-Submitted` header with a value other than `no`. |
   | `auto_reply` | It has `X-FC-MachineGenerated: true`, `X-Autoreply` or `X-Autorespond`, or its subject starts with "out of office autoreply", "autoreply", "undeliverable:", "delivery failure:" or "returned mail:". |
   | `bulk` | Its `Precedence` is bulk, junk, list or auto_reply. |
   | `delivery_report` | It is a `multipart/report`, or its `Return-Path` is empty. |
   | `system_sender` | It comes from `mailer-daemon` or `postmaster`. |
   | `sender_domain` | The sender is outside the mailbox's domain. |
   | `not_authenticated` | The sender check above fails. |
   | `empty`, `too_long`, `unreadable` | After removing quoted history there is no text, more than 8,000 characters remain, or the body cannot be read. |
   | `unknown_sender` | No single active, verified requester has the address. |

2. **Forward**: the subject starts with `FW:` or `Fwd:` and the body contains the forwarded `From:` block. The whole text, including the forwarded message, opens a new request, even when the subject carries a thread reference.
3. **Reply**: the message belongs to one of the sender's own threads. OpenService tries these in order:
   - the `[ref:…]` reference in the subject, or the last one in the body;
   - an `In-Reply-To` or `References` header naming an incident email OpenService sent;
   - a reply prefix (`RE:`, `AW:` or `R:`) followed by the record number as a separate word.

   A reply comments on the request or answers the incident, exactly like a gateway reply. A reference to someone else's thread is never followed.
4. **New**: anything else opens a new request for the sender.

Before acting, OpenService cuts the text at the first reply separator: `-----Original Message-----`, the Outlook `_____` line followed by `From:`, or an "On … wrote:" line. It also drops the trailing block of lines quoted with `>`, including blank lines between them; answers written between quoted lines are kept with the quotes. It prefers the plain-text part and otherwise strips the tags from the first HTML part. Attachments are not read.

The Message-ID identifies a delivery, so a mail server may redeliver freely. A repeated message returns `duplicate: true` and changes nothing, whether it acted or was ignored. A message that acted is not classified again, so it returns the same `record` and `thread_id` even after the mailbox settings change.

## Results and limits

The response is `{"result": {...}}` with `outcome` set to `new`, `reply`, `forward` or `ignored`, and `duplicate`. Messages that acted also include `record` (the employee's view) and `thread_id`. Ignored messages include `reason`. The administrator's mailbox page lists the last 100 ignored messages for 30 days, with the claimed sender, the time and the reason, next to the accepted deliveries.

| Status | Meaning |
|---|---|
| 200 | Classified: acted on, ignored or recognised as a duplicate |
| 400 | No Message-ID, no single From address with a domain, unparseable headers, or query parameters |
| 401 | Missing or invalid key |
| 403 | The key's account is not this active mailbox's gateway, or the key is not a write key for `sc_request`. A `text/plain` or form body also needs the browser CSRF token. |
| 404 | Unknown mailbox |
| 409 | No receiving server identifier is configured |
| 413 | The message is larger than 1 MiB |
| 415 | The body is not `message/rfc822` |

## Compatibility and open work

OS-DISC-INBOUND-MAIL-02 follows the Brazil inbound email documentation (pages updated 10 September 2026, retrieved 2 December 2026):
- **Classification order:** forward, then reply by watermark, reply prefix with record number, or `In-Reply-To`, then new.
- **Prefixes:** reply `re:`, `aw:`, `r:`; forward `fw:`, `fwd:`.
- **Reply separators:** the two default separators.
- **Ignore lists:** the default `glide.pop3.ignore_headers`, `ignore_senders` and `ignore_subjects`, the sender-equals-recipient filter, and duplicate Message-ID handling.

Deliberate differences:
- **Sender authentication:** ServiceNow documents no SPF, DKIM or DMARC check on inbound mail and runs unknown senders as Guest. OpenService requires a DMARC pass from the configured server and never acts for an unknown sender.
- **Wider ignore rules:** it ignores every `Auto-Submitted` value except `no`, plus `Precedence` bulk mail and the common `X-Autoreply` headers.
- **Fixed lists:** the prefixes, separators and ignore lists cannot be changed.
- **Not supported:** reprocessing ignored mail and Outlook `thread-index` matching.
- **Limits:** 8,000 characters of text instead of 524,288, and no attachments (Brazil keeps up to 30, totalling 18 MiB).

The open parts are tracked as OS-DISC-INBOUND-MAIL-03 and -04 in the [roadmap](roadmap.md).

Sources:
- [Inbound email action processing](https://www.servicenow.com/docs/r/platform-administration/inbound-action-processing.html)
- [Criteria for matching email](https://www.servicenow.com/docs/r/platform-administration/inbound-action-type-criteria.html)
- [Watermarks](https://www.servicenow.com/docs/r/platform-administration/c_WorkingWithWatermarks.html)
- [Available system properties](https://www.servicenow.com/docs/r/platform-administration/r_AvailableSystemProperties.html)
- [Email filters](https://www.servicenow.com/docs/r/platform-administration/c_EmailFilters.html)
- [Email user matching](https://www.servicenow.com/docs/r/platform-administration/r_MatchingEmailToExistingUsers.html)
- [Message body size limits](https://www.servicenow.com/docs/r/platform-administration/r_EmailBodySizeLimitProperties.html)

## Verification on 2 December 2026

- **Full gate** (`sh scripts/verify.sh`, Java 27, Spring Boot 4.2.0): 35 script tests, 2,254 Java tests with 0 failures, errors or skips, and the JavaScript coverage check all pass.
- **Coverage of the changed production files** (JaCoCo, exact counts):

  | File | Lines | Branches | Methods |
  |---|---|---|---|
  | `RawInboundMail.java` | 125/125 | 134/134 | 10/10 |
  | `InboundMail.java` | 19/19 | 90/90 | 10/10 |
  | `Migrations.java` | 576/576 | 276/276 | 3/3 |
  | `WebController.java` | 3,219/3,219 | 3,123/3,123 | 46/46 |
  | `ApiKeys.java` | 87/87 | 68/68 | 5/5 |
  | `WorkWorker.java` | 116/116 | 68/68 | 4/4 |

  Repository totals: lines 25,867/25,867, branches 19,879/19,879, methods 1,968/1,968.
- **Against the previous code:** the three new workflow tests fail. `rawInboundMailRun` expects 409 and gets 403, because the raw route does not exist. `rawInboundMailIgnored` and `rawInboundMailBoundaries` expect 200 and get 400, because `authserv_id` is refused.
- **Docker walkthrough** (fresh image, PostgreSQL, schema 123):
  - Before the identifier was set, a raw post returned 409.
  - A new message opened a request with the quoted history removed, and the other employee got 404 for it.
  - A reply by reference commented on the same request, and a forward carrying the reference opened a new one.
  - An out-of-office reply (`auto_submitted`), a bounce (`delivery_report`) and a spoofed sender (`not_authenticated`: `dmarc=fail` on top, a forged pass below) were ignored.
  - After an application restart, every redelivery returned `duplicate: true`.
  - Final state: 2 requests, 3 receipts, 1 comment and 3 ignored entries, shown on the administrator's mailbox page. A `text/plain` post without the CSRF token was refused with 403.
