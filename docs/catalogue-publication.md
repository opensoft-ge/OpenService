# Publishing a service catalog revision

An administrator can change the form, audience and fulfillment plan for an existing offering while employees continue to order its current version. A second administrator reviews the proposed version. Publication keeps the offering's URL and applies all approved changes together.

## Publish a change

1. From **Manage catalogue offerings**, open the offering and choose **Review and publish versions → Check out working copy**. To introduce a new offering through review, create it as inactive first. Checkout copies its description, questions and conditions, eligible group, routing group and team workflow.
2. Choose **Edit working copy**. Use the existing question, eligibility, routing and team workflow editors. Only the checkout owner can change the copy. During checkout, direct writes to the original offering return a conflict. Its published form, audience and revision stay available for ordering.
3. Return to **Review and publish versions**. Compare the current and proposed configurations. Enter sample answers under **Preview the requester form**. The preview runs the same typed and conditional answer checks used for ordering. It creates no request or fulfillment work.
4. Enter a reason and **Submit for review**. The working copy freezes at submission. The author can withdraw it to make further changes. A different administrator can **Return for changes** with a reason or **Approve and publish**. Publication activates the offering. If a referenced group has been removed, return the draft and correct the group before publishing.
5. Employees opening the catalog now see the approved form if they belong to its current audience. Someone who opened an older form must reload before placing a new order. Replaying an already placed order with the original key and payload returns its original request. Staff complete that request under the plan it received at order time.

The release page shows the latest 50 checkout and decision events with the actor, reason, time and offering revision. An administrator can discard a working copy with a reason, including one left by a former colleague. Discard removes the draft and allows the original to be checked out again.

## API and operator behavior

An administrator reads or operates the release at `/api/openservice/catalogue/{offering_id}/release`. GET returns the current offering, checkout owner, working copy and recent history. POST accepts the following operations.

| Operation | Required fields in addition to the operation | Result |
| --- | --- | --- |
| `checkout` | Current live `revision` | Returns a private inactive copy and its ID. |
| `preview` | `draft_id`, working `revision`, optional `answers` object | Validates sample answers and returns their labels and values. |
| `submit`, `withdraw` | `draft_id`, working `revision`, `reason` | The author freezes or reopens the draft. |
| `return`, `publish` | Same fields | An independent administrator records a decision on the submitted revision. |
| `discard` | Same fields | Releases the checkout and retains its decision history. |

Edit the copy with the existing catalog administration endpoints using the working copy's ID and revision. Group references, review state, draft identity and revisions are checked again on the server. If two reviewers publish simultaneously, one succeeds and the other receives HTTP 409. A removed group can produce HTTP 404 at publication. The original remains available and the pending review is preserved.

Existing direct administration remains available outside checkout. Each direct save changes the live offering immediately. Use checkout when several edits should reach employees together or when an independent decision is required.

## Verification

Run the focused suite with Docker and Chromium available.

```sh
./mvnw -B -Dtest='WorkflowTest#reviewedCatalogPublication,PostgresWorkflowTest#reviewedCatalogPublication,BrowserTest#catalogDraftPublicationJourney,MigrationsTest#catalogPublicationUpgradesExistingOffering' test
```

The HTTP scenario orders during review, tests stale and competing decisions, changes the audience, places and fulfills the revised order, and follows the original request. The browser scenario uses separate author, reviewer and employee sessions and checks the desktop and mobile review page. The migration scenario upgrades an existing offering from schema 109 and reopens a checkout after restart. A Docker Compose drill also backed up a submitted review and restored it into a second installation. There, an independent administrator published the recovered draft. A team member completed both the pre-publication pickup and the new two-step delivery. The employee could still read both outcomes. A second drill interrupted the transaction at the final decision-history write. The original offering and pending review survived, and retrying after recovery produced one publication.

The feature suite passed 2,124 Java tests, including 169 Chromium and 164 migration tests, plus 35 Python tests. Across the repository, JaCoCo recorded 23,894/23,894 executable lines, 18,500/18,500 branches and 1,805/1,805 methods. The eight changed Java files accounted for 3,806/3,806 lines, 3,475/3,475 branches and 88/88 methods. Browser coverage passed for all four tracked JavaScript modules.

## Compatibility

The comparison used Brazil Service Catalog documentation on 23 November 2026. OpenService implements isolated revisions and a synchronous, independent administrator review. Delegated catalog-editor roles, template-restricted authoring, selectable review subflows and Virtual Agent conversation preview remain open. [Edit a catalog item](https://www.servicenow.com/docs/r/servicenow-platform/service-catalog/edit-cat-item-cat-builder.html) · [Set up item review](https://www.servicenow.com/docs/r/servicenow-platform/service-catalog/set-up-cat-builder.html) · [Conversational preview](https://www.servicenow.com/docs/r/servicenow-platform/service-catalog/catalog-builder-preview-topic.html)
