# Product lifecycle management — sample application knowledge

This public example illustrates how to describe a product lifecycle application for test planning. The roles, values and scenarios are illustrative. Confirm the rules for the application and environment you test.

## How a request moves through the application

A coordinator creates a request from a workflow template. The template supplies tasks and documents, and a form determines which fields appear during creation and editing. Reviewers from different teams can work on the same request through different dashboards. Use the request ID to follow the work across views. A title can be reused when a request is cloned.

A team dashboard can have two independent conditions for showing an item. The request must contain the item, and the dashboard must be configured to display it. Access to the dashboard, visibility of a row and permission to act on that row are separate questions. Record each observation when investigating a missing or disabled action.

## Testing configuration and summary together

Use a test request with known tasks, documents and fields. Record the starting configuration so the tester can restore shared settings after the check.

| Scenario | Action | Evidence to collect |
| --- | --- | --- |
| Add a configured item | Add an eligible item, review the change and save. Reopen the same request. | The intended item appears once in the expected summary section. |
| Reorder a list | Start with tasks A, B and C. Move C to the first position, save and reopen. | The configuration and the summary both show C, A, B with the same three task identities. Also try cancelling an unsaved reorder. |
| Update status | With an eligible role, change the status of one task. Open the same request from a second supported view. | Compare the persisted status and available actions using the documented transition and refresh rules. |
| Save metrics and notes | Configure an eligible field, enter a distinguishable value and add a note. Reopen the request. | Verify both values on the intended request. An empty section can also indicate missing configuration. |
| Check resources and audit | Add a test link and perform a change that the application is expected to audit. | Reopen the link and find the audit entry for the same request and action. |
| Filter related records | Identify a known record, apply a filter, clear it and repeat from the summary. | Compare record IDs under equivalent filters. Capture which action produced an error if a fetch or navigation fails. |

## Documents and notifications

For a happy-path email check, select two distinguishable test documents, remove or exclude one, and send to a test mailbox. Open the delivered attachment and compare its contents with the intended document. A success message on the sending screen verifies only one step of delivery.

For a rejection email, use a documented condition on a separate test request. Record the request ID and rejection reason before opening the email. Follow the event link and compare the destination ID. If the template requires a reason, compare the delivered text with the recorded reason. Using a clone with a similar title helps expose incorrect links.

## Boundaries, integrations and release evidence

A synthetic rule might say, “One eligible request can contain up to three supporting forms.” Start with two valid forms and save a third. Then start with three and attempt a fourth. Compare the saved count and original form IDs after each attempt. Use the actual documented limit for a real application.

For an asynchronous integration, distinguish submission, downstream processing and final completion. Capture the status and observation time at each checkpoint. If the expected processing window is unspecified, report the elapsed time and ask for the applicable rule.

Keep TEST and BETA results separate. For a dashboard rollout, validate newly created records and historical backfill independently. A retry adds new evidence for its environment; retain the earlier attempt so a reviewer can see what changed.

## When a dashboard value looks wrong

1. Check whether the activity applies to the record. Compare a record containing an unfinished task with one created from a template that omits the task.
2. Record the original value, save once through the usual screen and reopen the same record. Compare the same field in the source and the dashboard. Capture the first result before retrying.
3. For a linked account, trace the account identifier through both systems. Compare account names separately from event titles. Check an already-linked record as well as a first-time handoff.
4. When configuration moves between environments, use stable identities to reconcile settings. Test two unrelated settings that share a numeric ID and verify that older records still point to their original fields.
5. For a date filter, test the day before, the cutoff day and the day after. Record the date field used and confirm whether the cutoff is inclusive.
