# Standard changes

A desk can approve a routine procedure once and reuse it for individual change requests. Each request gets its own change number, work plan, required team tasks and execution history. The request keeps the edition and reviewer that authorized it.

## From procedure to completed change

1. Open **Change requests → Standard change catalog** from the staff workspace. Propose a procedure, select the fulfillment group, and explain why the procedure is suitable for repeat use. Enter the implementation, expected impact, backout and verification plans. Score impact and likelihood from 1 to 5. Their product must be below 6. Enter one to eight tasks, one per line, in execution order.
2. Sign in as a different account administrator with change access. Open the proposal, read the plans, risk inputs and tasks, and record a reason for approval or rejection. Approval publishes that exact edition. A rejected proposal can be revised and reviewed again.
3. As a desk agent, open the published edition and select **Create change request**. Open the change plan to see the source edition and reviewer. Open the work tasks to see the assigned team and predecessors. The generated change enters Approved when the local transition and approval rules permit it. A desk configured to require record-specific approval still receives the change in Review.
4. Complete any local review, then move the change into Implement. A member of the fulfillment team or an authorized administrator claims the first task, performs the work and records its outcome. Continue in order. The desk can close the change after all required work is complete.
5. To change the procedure, propose a revision and have it reviewed independently. The published edition stays available during review. A retirement proposal also requires an independent decision. After retirement, existing changes retain their plans, tasks and approval evidence.

## Retries and access

The browser supplies a submission key for each order form. API clients submit `POST /api/openservice/standard-changes/{id}` with `operation` set to `order`, the selected `version`, and a unique `key`. Retry an interrupted submission with the same account, key, template and edition. The response identifies the original change even after restart or retirement. Using that key for a different order returns a conflict. An order first submitted against a superseded edition also returns a conflict. Refresh the catalog before placing a new order.

Order creation is transactional. A failure in the underlying change, plan or team-task workflow rolls back the order and leaves its key available for a corrected retry. The approval only applies to the generated change at its initial review revision. If the approving administrator loses authority or its recorded authorization revision changes, submit a new procedure edition for independent approval. A current change approval requirement continues to apply to individual requests.

The catalog uses the installation's staff change permissions and group visibility. A procedure has one fulfillment group and sequential tasks. The detail page lists recent proposal decisions. The change plan preserves the source edition for an individual change throughout its lifetime.

## Compatibility

OpenService implements the reviewed low-risk procedure, ordered change tasks and lifecycle of a published template. ServiceNow documents additional controls for catalog audiences, attachment copying and template fields. These remain follow-up work. [Standard change catalog](https://www.servicenow.com/docs/r/it-service-management/change-management/c_StandardChangeCatalogPlugin.html) · [Change task templates](https://www.servicenow.com/docs/r/it-service-management/change-management/create-a-standard-change-task-template.html) · [Modify or retire templates](https://www.servicenow.com/docs/r/it-service-management/change-management/manage-standard-change-template.html)

## Verification

The dual-database acceptance scenario exercises rejection and independent approval, competing submissions of the same order, stricter local approval rules, rollback and retry after the local workflow refuses the transition to review, revision and retirement. The Chromium scenario starts in the change workspace and uses the actual forms in desktop and mobile layouts. The migration test upgrades a database with an existing change and restarts with a pending template.

Run the focused suite with the repository's configured JDK and Docker available:

```sh
./mvnw -B -Dtest='WorkflowTest#standardChangeCatalog,PostgresWorkflowTest#standardChangeCatalog,BrowserTest#standardChangeCatalogJourney,MigrationsTest#standardCatalogPreservesExistingChangesAcrossRestarts' test
```

For full acceptance, run `sh scripts/verify.sh`. For an upgrade drill, build the runtime image and pass it and the previous runtime image to `bash scripts/restore-drill.sh NEW_IMAGE PREVIOUS_IMAGE`. A disposable Compose installation was also exercised from independent approval through closure, retirement, application restart and replay of the original submission. In a second installation a member of the assigned team claimed and completed both tasks, and a desk agent outside the group received a denial for each claim.

The feature suite passed 2,119 Java tests, including 168 Chromium and 162 migration tests, and 35 Python tests. JaCoCo recorded 23,745/23,745 executable lines, 18,428/18,428 branches and 1,797/1,797 methods across the repository. The six changed Java files accounted for 4,393/4,393 lines, 3,753/3,753 branches and 120/120 methods. Browser JavaScript coverage checks passed for all four tracked modules. The Docker restore drill upgraded a PostgreSQL installation from schema 108 to 109.
