# Delegate catalog editing to a business team

An administrator can assign a group to maintain the description, or both the name and description, of an existing offering. A member can check it out, edit a private working copy and submit the changes to a publisher. Employees continue to order the live version during review.

## Walkthrough

1. In **Service catalogue → Manage offerings**, open an offering and choose **Assign offering authors**. Select an existing group and its editable fields. Requester and agent accounts in that group can work on active offerings.
2. A member follows **Service catalogue → My assigned offerings**, selects the item and chooses **Check out offering**. One person owns the working copy. The author sees the published text and only the assigned editing controls. Eligibility for ordering and group membership for editing are independent.
3. The author saves the proposed wording and selects **Submit to publisher** with a reason. The submission must change the live name or description. A submitted copy is frozen. The author can withdraw it for further editing before the publisher decides.
4. An administrator opens **Manage offerings → Awaiting publication review**, compares the working copy with the live version, then returns, publishes or discards it with a reason. The author can still see a return reason after saving a further revision. Write decision reasons for the author.
5. Once published, the usual employee order form uses the approved wording. Previously placed requests retain their order-time snapshots. The offering keeps its URL, questions, requester audience, fulfillment team and workflow.

## Revocation and recovery

Removing group membership, disabling an author account or deleting the assigned group prevents further author access. A publisher checks the author’s current authority again before publication. Changing the assigned group or the field scope invalidates its existing working copy, including when the previous policy is subsequently restored. A publisher can discard a stranded draft with a reason. Saving the same policy preserves current work. Membership checks use current membership, so reinstating a user can restore access to a draft made under the same assignment.

Schema 114 adds an offering-level grant and a grant revision to native checkouts. Existing administrator drafts stay editable under their original release rules. The release journal records the actual delegate and independent publisher for their respective operations.

## API

| Route | Operations |
| --- | --- |
| `/api/openservice/catalogue/{id}/authors` | Administrators GET the policy or POST `group_id`, `scope` and `revision`. Use `description` or `name_description` for the scope. An empty group removes the assignment. |
| `/api/openservice/catalogue-authoring` | GET the signed-in user's assigned offerings. |
| `/api/openservice/catalogue-authoring/{id}` | GET the published text, current authority revision, checkout availability, own draft and last publisher decision on that submission. POST `checkout`, `save`, `submit` or `withdraw`. |
| `/api/openservice/catalogue/{id}/release` | The existing administrator review handles `return`, `publish` and `discard`. |

Author commands carry `operation`, `authority_revision` and `revision`. Checkout uses the live revision. Other actions require the current `draft_id` and working revision. Save accepts precisely the assigned text fields. Submit and withdraw require a `reason`. An unassigned item returns 404. A stale revision or a second checkout returns 409. Invalid fields return 400. The delegate cannot use the administrator's release, audience or routing endpoints.

## Scope and evidence

**OS-CAT-PUB-02** covers offering-level delegation in OpenService, mapped to OS-PARITY-04/08/09 and the service catalog workstream. ServiceNow Brazil documents item-owner and template-based editing, configurable restrictions and separate catalog roles. The local group and two text-field scopes implement one part of that model. Reusable authoring templates, question-level restrictions and catalog-wide editor inheritance remain open under **OS-CAT-PUB-04**. **OS-CAT-PUB-03** covers conversational assistance within the same authority. Research checked Brazil Patch 2 and Service Catalog on 23 November 2026. The separate Store application build was unverified. The runtime remains Java 27 and Spring Boot 4.2.0. [Catalog Builder permissions](https://www.servicenow.com/docs/r/servicenow-platform/service-catalog/edit-cat-item-cat-builder.html) · [Template restrictions](https://www.servicenow.com/docs/r/servicenow-platform/service-catalog/create-cat-item-template-cat-builder.html) · [Service Catalog roles](https://www.servicenow.com/docs/r/servicenow-platform/service-catalog/r_ServiceCatalogManagementTermsandRoles.html) · [Spring Boot requirements](https://docs.spring.io/spring-boot/system-requirements.html)

The focused workflow tests use the HTTP API on both supported databases and cover competing authors, unauthorized fields, stale submissions, membership removal and an order after publication. Chromium exercises the administrator and requester on desktop and mobile screens in both themes. The upgrade tests exercise old checkouts and migration rollback. [Workflow tests](../src/test/java/ge/opensoft/openservice/CatalogueAuthorAcceptance.java) · [Browser walkthrough](../src/test/java/ge/opensoft/openservice/CatalogueAuthorBrowser.java)

## Reproduce and qualify the workflow

Run the focused suite from the project root with Docker and Chromium installed.

```sh
./mvnw -B -Dtest='WorkflowTest#delegatedCatalogOffering,PostgresWorkflowTest#delegatedCatalogOffering,BrowserTest#delegatedOfferingHandoff,MigrationsTest#delegatedAuthorsUpgradeKeepsExistingCheckouts' test
```

A Docker Compose walkthrough on PostgreSQL placed one employee order before the change and another after it. The private working copy survived an application restart and a restore into a separate installation. Removing the author from the group blocked publication. After the publisher returned the change, the author revised it and saw the publisher’s reason. One publication succeeded, a repeat returned HTTP 409, and both order descriptions matched their respective published versions. A separate image upgrade and restore drill passed from schema 113 to 114.

The isolated change passed 2,144 Java tests and 35 Python operator checks. These included 173 Chromium tests and 172 migration tests. One HR onboarding browser test timed out on the first run and passed in a clean rerun of the entire affected test group with its original assertions and timeout. With the pre-existing enterprise edits applied, all 2,148 Java tests passed. No test was skipped. The four changed Java files covered 3,859 executable lines, 3,344 branches and 66 methods with zero missed. Across the isolated Java application the corresponding counts were 24,562, 18,795 and 1,845 with zero missed. The separate browser script gates covered all 163 lines, 83 branches and 26 functions.
