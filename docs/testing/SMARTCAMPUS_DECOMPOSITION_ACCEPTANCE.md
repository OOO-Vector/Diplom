# Controlled SmartCampus decomposition acceptance

This procedure is for an authorized operator using the existing private Google Cloud environment. Execution is pending. The recorded incident revision, `9fd7a0208a1e48b89d443b4636c8176e53f48733`, predates the fix and cannot validate the candidate. Keep the environment private and use its existing authorized IAP access and configured HTTPS origin. [Production attribution](../expertise/backend/submission/evidence/PRODUCTION_AND_INCIDENT.md).

## Preconditions

1. Obtain explicit approval for **one paid decomposition provider request** and record the approver and approved time window. Arrange the test with the release operator. Before submitting, verify that the running backend and frontend image digests match an approved build of the final PR #86 revision. If the private deployment still serves the earlier incident revision, stop and report that an independently authorized release is required.
2. Use a disposable SmartCampus project and an enrolled evaluator account with Owner access. Use a dedicated evaluator database with an available admission slot. The budget counts existing AI operation rows across the database, including previous admissions. Use limit 1 for an empty evaluator database, or an operator-approved ceiling with exactly one remaining slot and no other users or queued paid work. Verify the queue is idle before proceeding. No reset, deletion, or change to the shared database is part of this test.
3. Have the operator verify the following effective configuration before the window. Keep the approved model, reasoning effort and limits fixed. Credentials remain in the deployed secret store. If any of the controls cannot be confirmed, stop before submitting.

| Control | Required for this test |
| --- | --- |
| `TEAMAI_EVALUATOR_ENABLED`, `TEAMAI_EVALUATOR_ACTORS` | `true`, enrolled test actor only |
| `TEAMAI_EVALUATOR_OPERATION_LIMIT` | Exactly one remaining admission on the dedicated evaluator database |
| `TEAMAI_OPERATIONS_MAX_ATTEMPTS` | `1` |
| `TEAMAI_LLM_ENABLED`, `TEAMAI_LLM_DECOMPOSITION_ENABLED` | Both `true` |
| `TEAMAI_LLM_ASSISTANT_ENABLED`, `TEAMAI_LLM_EXPLANATION_ENABLED`, `TEAMAI_EMBEDDING_ENABLED` | All `false` |
| Decomposition limits | Record the effective values. Reviewed defaults are 830,000 input bytes, 20,000 output tokens and 80,000 ms provider timeout, within the 90 s operation deadline and 120 s lease |

## Perform one submission

1. Sign in through the existing IAP connection at the configured HTTPS origin. Open the disposable project in **server mode**, go to Planning, and upload the repository's [SmartCampus TXT fixture](../../backend/src/test/resources/ai/smartcampus.txt) with the title `SmartCampus controlled acceptance`. Record the specification ID and version. The underlying `POST /api/v1/projects/{projectId}/specifications` should return 201.
2. With the browser Network panel open, select this exact version and click **Decompose into tasks** once. Confirm that there is a single empty-body `POST /api/v1/projects/{projectId}/specifications/{specificationId}/decompositions` with an `Idempotency-Key` and that the server returned 202. Record the operation ID and `Location`. If the result of the submission is uncertain, reconcile through the existing operation view and operator records before any further action. The approval for this procedure excludes explicit retries and new submissions.
3. Let the UI poll the operation or read the authenticated `GET` at `Location` until completion or failure. Allow up to three minutes from acceptance for queueing, execution and polling, then mark the run inconclusive if still nonterminal. Record UTC time, revision and image digests, operation ID, status, attempt, duration, provider, model and reported input/output counts. Preserve nullable counts. On failure also record the API error code, retryable flag, correlation ID and the bounded `diagnosticReason` from the matched worker log. Leave request bodies, authorization headers and raw provider output out of the evidence.
4. On completion, follow the returned `result` URL and reload to verify one persisted draft for the selected specification version with `originOperationId` matching the operation. Use its ETag as `If-Match` on an empty-body `POST /api/v1/projects/{projectId}/backlogs/{backlogId}/validation`. Require 200 and `valid: true`. Review the draft against all nine requirements in the fixture, including concurrency, roles, approval audit, notifications after commit, UTC analytics, persistence, deployment and CI. Every executable task needs measurable acceptance criteria and an exact reference. Check the dependency direction and verify that no approval or publication occurred.
5. The pass condition is one provider request, one completed operation and one valid persisted draft with coverage of all nine requirements. Have the operator corroborate the single attempt in the operation history and the provider invocation record, if available. If validation or coverage fails, record the mismatch and stop. A single successful run establishes acceptance for that revision, model setting and fixture. The exact rejection reason from the original incident remains unknown.

The [OpenAPI contract](../api/openapi.yaml) defines the operations and response fields. The [Planning design](../architecture/Planning_MVP.md) describes the diagnostics and retry policy.
