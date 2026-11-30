"""Build the versioned decision-conflict CSVs without network access."""

import argparse
import csv
import hashlib
from itertools import product
from pathlib import Path
import random

DIRECTORY = Path(__file__).resolve().parent
SEED = 47031
VERSION = "1.0.0"
FIELDS = (
    "id", "decision_a", "decision_b", "project_context",
    "label", "conflict_type", "group_id", "source",
)
SPLIT_COUNTS = {"train": 7000, "validation": 1500, "test": 1500}
CATEGORIES = (
    "Architecture", "Technology", "Database", "Security", "API",
    "Business Logic", "Infrastructure",
)
ADR_URLS = {
    "decision-log": (
        "https://github.com/alphagov/govuk-infrastructure/blob/main/docs/"
        "architecture/decisions/0001-record-architecture-decisions.md"
    ),
    "canonical-store": (
        "https://github.com/KevinSGarrett/ProjectPipeline/blob/main/adr/"
        "ADR-0007_use_postgresql_as_canonical_state_with_transactional_inbox_and_outbox_records.md"
    ),
    "inference-delivery": (
        "https://github.com/aws-solutions-library-samples/global-capacity-orchestrator-on-aws/"
        "blob/main/docs/adr/0003-dedicated-inference-response-streaming-path.md"
    ),
}
SPEC_EXAMPLES = {
    "java-runtime": (0, 3),
    "canonical-store": (0, 0),
    "endpoint-auth": (0, 3),
    "api-style": (0, 0),
}

# Each card has a key and a domain, two mutually exclusive active decisions,
# then three proposals compatible with the first decision and three with the second.
# Within each category the final two cards are reserved for validation and test.
CARDS = """
Architecture|decision-log|platform architecture governance
Record binding architectural decisions in versioned ADRs.|Keep binding architectural decisions solely in an appendable issue register.
Version the decision rationale alongside the affected source changes.|Require a superseding ADR when replacing an accepted architecture decision.|Use issue comments for discussion and link the adopted decision to its repository record.
Put each adopted architecture decision in the issue register as its only official record.|Track the decision history solely through dated updates to the architecture issue register.|Drop repository decision records and point audit requests to the issue register.

Architecture|module-writes|an ordering platform
Only the billing module may mutate invoice state.|Let each order-management module mutate invoices through the shared invoice repository.
Submit invoice adjustments through the billing module's command handler.|Record customer disputes separately and ask billing to update invoice status.|Have the migration call a billing-owned operation to backfill invoice statuses.
Let fulfillment update the invoice row while closing an order.|Expose the invoice repository to the sales module for direct credit corrections.|Have the order module commit invoice changes through the common repository.

Architecture|delivery-style|a warehouse dispatch platform
Send dispatch commands through a durable asynchronous queue and prohibit direct dispatch RPCs.|Deliver dispatch commands with synchronous RPC calls and prohibit queued dispatch commands.
Acknowledge shipment acceptance after persisting the dispatch command to the broker.|Move dispatch retries to the queue consumer and keep RPC limited to status queries.|Publish dispatch requests to a durable queue from the transaction outbox.
Wait for the dispatch service's direct reply before acknowledging the shipment.|Retry dispatch through the caller's synchronous client without enqueueing the command.|Call the dispatch endpoint from the shipment handler instead of publishing a dispatch job.

Architecture|deployment-unit|an internal workflow platform
Release the workflow modules together as one deployable package.|Make the scheduler and worker independently releasable and allow separate version rollbacks.
Run scheduler and worker processes with the same immutable release package and advance them together.|Promote one artifact containing every workflow module as a single release.|Roll back the scheduler and workers to the previous package as one operation.
Ship a worker update while leaving the scheduler artifact at its current version.|Version the worker image independently and pin separate deployment revisions.|Allow production to roll back the scheduler without replacing the worker release.

Architecture|integration-direction|a document indexing platform
Require the indexer to retrieve changes from the document service using a cursor.|Require documents to reach the indexer through callbacks initiated by the document service and disallow polling.
Store the last cursor after each successful scan of the document change feed.|Schedule the indexer to request the next batch of source changes every minute.|Recover an indexing outage by having the indexer read forward from its saved checkpoint.
Expose an indexer receiver that the document service calls when a document changes.|Have the document service retry delivery to the indexer's callback URL after a transient failure.|Replay missed changes by resending source notifications to the indexer.

Architecture|projection-ownership|a subscription management platform
Treat the reporting projection as read-only and apply subscription changes through the billing command service.|Route subscription corrections through the reporting write API and replicate its changes back to billing.
Have the support dashboard send all plan corrections directly to the billing command service.|Rebuild incorrect projections from the billing event log and refuse corrections submitted to reporting.|Give every reporting database role read-only access and require support to submit corrections to billing.
Have customer support edit the plan in reporting and publish that correction downstream to billing.|Implement an administrative write endpoint on the reporting service for subscription corrections.|Propagate a reporting-side plan adjustment back to the billing tables.

Technology|java-runtime|a JVM service platform
Use Java 21 exclusively.|Standardize every service runtime on Java 17.
Set the container runtime to a JRE 21 image.|Build the service with a Java 21 toolchain and run it on a Java 21 base image.|Use a Java 21 runtime for both the API and its batch workers.
Use Java 17 instead.|Pin the production container to a Java 17 runtime.|Set the CI and production service runtime to JDK 17.

Technology|web-rendering|an online catalog
Serve pre-rendered HTML for public catalog routes before browser JavaScript runs.|Serve an empty application shell for public catalog routes and render product content exclusively in the browser.
Include the product title and price in the first HTML response.|Hydrate interactive widgets after the full product listing has been rendered into the initial document.|Build static HTML snapshots of catalog pages and add interactions with client JavaScript.
Return a root div with scripts and fetch every product field after mounting the app.|Place the product listing exclusively in client components that run after page load.|Replace the pre-rendered catalog with a static shell that fills in all catalog content in the browser.

Technology|build-tool|a multi-module JVM application
Use Gradle as the sole build entry point for packaging application modules.|Use Maven as the sole build entry point for packaging application modules.
Make CI assemble release artifacts through the Gradle wrapper.|Generate the distribution from a Gradle convention plugin.|Run integration-test packaging as a Gradle task.
Publish releases by running the Maven wrapper on the parent POM.|Move package assembly into a Maven lifecycle binding and invoke Maven directly in CI.|Require developers to build distributable modules with Maven.

Technology|dependency-lock|a JavaScript delivery platform
Build release images from the committed dependency lockfile and fail on lock drift.|Resolve dependencies afresh for each release and ignore the committed lockfile.
Enable frozen install in the release job.|Use a build step that rejects manifest versions inconsistent with the lockfile.|Copy the tracked lock into the image build context and install its exact dependency graph.
Remove the lockfile from the release image build context before dependency resolution.|Allow the resolver to choose new transitive versions during every release without using the repository lock.|Delete the tracked lock before installing dependencies in the publishing job.

Technology|client-generation|a platform with typed SDKs
Commit generated SDK code and ship it from source control.|Generate SDK code at package build time and keep generated source out of version control.
Open a pull request containing refreshed generated SDK files whenever the contract changes.|Publish the package from the generated SDK checked into the release commit.|Review generated client diffs in the repository before merging schema changes.
Ignore generated client files in Git and emit the SDK as a transient build artifact.|Run the generator during packaging and publish its output without committing it.|Delete tracked generated sources and rebuild them in every SDK release job.

Technology|decimal-money|a settlement calculation service
Represent monetary intermediates with exact decimal arithmetic until final rounding.|Represent monetary intermediates with binary floating-point arithmetic until final rounding.
Keep tax and fee subtotals in BigDecimal through the aggregation step.|Evaluate the entire fee formula with exact decimals and round once at the end.|Accumulate prorated charges using an exact base-ten numeric type.
Convert fee components to IEEE 754 doubles before adding them.|Keep prorated fees in a double accumulator and convert only the final value to decimal.|Evaluate the intermediate tax calculation with binary floating-point operations.

Database|canonical-store|an orchestration persistence platform
Use PostgreSQL as the authoritative store for workflow state.|Use the workflow engine's execution history as the authoritative store and keep PostgreSQL only for projections.
Use Redis for caching, with cache misses resolved from PostgreSQL.|Recover authoritative workflow state from committed PostgreSQL rows after restarts.|Reconcile engine events against PostgreSQL before accepting state corrections.
Rebuild PostgreSQL from workflow execution history after a discrepancy.|Resolve state disputes in favor of the workflow history and treat relational reads as projections.|Store the final workflow state only in the engine's execution history.

Database|outbox-boundary|a fulfillment event store
Commit inventory changes and their publish intents in the same database transaction.|Persist publish intents in a separate transaction only after committing inventory changes.
Roll back the reservation when inserting its outbox record fails.|Write the outbox entry using the same open connection and transaction as the stock decrement.|Have the relay consume the outbox row that was committed with the reservation.
Open a new transaction to insert the outbox record after the reservation commit returns.|Commit inventory first and let a background job write the publish intent later.|Acknowledge the inventory commit before starting the database transaction for its event record.

Database|delete-mode|a customer workspace directory
Keep retired workspace rows as tombstones with their original identifiers.|Physically delete retired workspace rows from the directory table.
Mark the retired workspace as deleted while retaining the row for audit queries.|Hide archived workspaces by filtering the deletion timestamp.|Preserve the workspace identifier through a soft-delete update.
Execute a DELETE on the workspace record when retirement completes.|Remove the directory row once the workspace is retired and preserve audit details only in a separate table.|Purge the retired workspace row so its identifier cannot be looked up in the directory.

Database|read-consistency|a profile update service
Serve the first profile read after a successful update from the primary database.|Route the first post-update profile read exclusively to an asynchronously replicated follower.
Keep the redirect after saving a profile on the primary read connection.|Tag the next profile request for writer routing once a profile change succeeds.|Fetch the updated profile from the writer before rendering the confirmation screen.
Use the follower read pool for the confirmation screen immediately after writing the profile.|Send the first profile lookup after the save redirect to an asynchronous read replica.|Keep writer connections out of the first post-save profile lookup and read from a follower.

Database|uniqueness|a multi-tenant customer directory
Enforce email uniqueness per tenant and allow two tenants to register the same address.|Enforce global email uniqueness across all tenants.
Make the unique key a composite of tenant ID and the normalized email.|Allow an address registered by one tenant to be registered by another.|Report duplicate email only if the normalized address already exists for the same tenant.
Add a unique database index on normalized email alone.|Reject an address used by any other tenant even when the current tenant has never registered it.|Use a shared identity registry that permits only one customer record for each email across tenants.

Database|audit-retention|an event audit store
Keep successful audit events queryable for at least 365 days.|Erase successful audit events at 180 days, including all queryable archive copies.
Move 181-day-old audit rows to a queryable archive and keep them there through day 365.|Partition by month and retain a queryable copy until at least the first anniversary of each event.|Take rows offline from the main table after six months while keeping them available through audit queries for a full year.
Run a 180-day lifecycle rule on both the hot tables and the queryable archive.|Purge all queryable copies of each audit event on its 180th day.|Reject audit searches for successful events older than 180 days because those records will be erased.

Security|endpoint-auth|a read-only public information API
Require JWT authentication for all endpoints.|Allow anonymous requests to every endpoint without requiring credentials.
Apply bearer-token verification to existing and newly added routes.|Reject any request lacking a valid signed JWT at the gateway before routing.|Keep health and metadata routes behind the same JWT check as all other routes.
Allow anonymous access to all endpoints.|Configure the gateway to forward requests with no credentials to every route.|Remove the mandatory token check for every endpoint.

Security|key-control|an encrypted backup service
Keep backup decryption keys under customer control with no provider-operated recovery key.|Require a provider-operated recovery key that can decrypt every customer backup independently.
Ask the customer key service to unwrap the data key during restore.|Limit recovery to keys controlled by the account owner.|Store encrypted backups alongside a key reference that the provider cannot use to decrypt them alone.
Wrap every backup key with a provider-controlled recovery key in addition to the customer key.|Enable provider support to decrypt backups when the customer key is unavailable.|Keep an independently usable decryption key escrowed with the provider for every backup.

Security|admin-network|an internal operations console
Expose the admin console only on a private network accessible through the VPN.|Expose the admin console on a public internet listener protected by authentication.
Put the admin hostname on a private load balancer requiring the corporate VPN.|Remove the public route and resolve the admin hostname via private DNS.|Have remote administrators first connect to the VPN before reaching the private listener.
Route the admin hostname through a public HTTPS listener behind SSO.|Make the admin console reachable over the internet without a VPN, while retaining MFA.|Use a public ingress and apply an identity check at the gateway.

Security|session-revocation|a session management platform
Enforce logout immediately by consulting authoritative session state on each protected request.|Let issued access tokens remain usable until expiration after logout, without a revocation check.
Invalidate the session on logout and reject subsequent requests using its still-unexpired token.|Check the token's session identifier against the live session store before dispatch.|Have every resource service enforce the current revocation state after signature validation.
Validate only the signature and expiry of previously issued access tokens after logout.|Delete the refresh session but continue accepting the old access token until its expiry.|Avoid querying session state during access-token checks and rely on the embedded lifetime after logout.

Security|approval-separation|a release approval portal
Require a different qualified reviewer to approve each submitter's own release request.|Allow qualified submitters to approve their own release requests.
Reject an approval when the reviewer ID equals the original submitter's ID.|Send submissions by release managers to a second eligible reviewer.|Apply the separation-of-duties check even if the request creator has approval permissions.
Allow the request creator to satisfy the approval gate when they have reviewer privileges.|Let a release manager submit and approve the same release using one account.|Remove the distinct-user check for requests raised by qualified reviewers.

Security|tenant-export|a customer data export service
Restrict tenant administrators' exports to records owned by their own tenant.|Allow tenant administrators to export records from every tenant in the assigned partner organization.
Constrain the export query to the tenant ID in the administrator's active session.|Treat a partner organization membership as insufficient to export another tenant's rows.|Build the partner report from the requesting tenant's own records even when other tenants share its parent account.
Expand the export filter to all tenant IDs under the administrator's partner organization.|Allow a tenant administrator to select a sibling tenant as the export target.|Include records from every tenant in the partner group in an administrator's data export.

API|api-style|a customer-facing inventory interface
Use a REST API for the inventory interface.|Expose the inventory interface solely through GraphQL.
Document the REST API using OpenAPI.|Publish HTTP resource schemas for the inventory routes.|Ship a reference for the inventory resource paths and HTTP methods.
Remove inventory REST routes and expose inventory exclusively through a GraphQL endpoint.|Publish only GraphQL inventory queries and mutations to customers.|Replace the inventory resource interface with GraphQL as its sole public transport.

API|pagination|a catalog search interface
Continue catalog pagination using opaque cursors and reject numeric offsets.|Continue catalog pagination using numeric offsets and reject opaque cursors.
Return a server-issued page token to be echoed for the next catalog request.|Encode the final sort key into an opaque continuation parameter.|Expose next-page links carrying only an opaque cursor as continuation state.
Expose a next-page URL with the current offset plus the page size.|Continue searches with a numeric count of records to skip.|Accept startIndex as the sole catalog continuation parameter.

API|idempotency|an integration endpoint for payment requests
A repeated payment request with the same key and payload returns the original result without a new charge.|A repeated payment request with the same key and payload produces a new charge.
Return the stored receipt when a client retries with the same idempotency key and body.|Consult payment-key state before charging a retried request.|After a timeout, reuse the previously committed charge result for an exact request retry.
Generate a second payment for an exact replay with the same idempotency key.|Use the key for tracing only and execute the charge again on matching retries.|Allow a network retry with the original key and body to create another charge.

API|inference-delivery|a model-serving gateway with separate inference and control operations
Add a dedicated incremental response path for inference and retain a buffered control plane.|Buffer all inference and control-plane responses until complete.
Emit inference response chunks as they arrive while leaving administrative HTTP responses buffered.|Write the streaming prelude only for inference and leave manifest endpoints on their existing response contract.|Add an inference-only handler that flushes generated tokens without converting management routes to streaming.
Wait for the inference backend to complete before writing any inference response bytes.|Return inference output as a complete payload through the same buffered response pattern as management requests.|Place an aggregator in the inference path that releases the generated body only after the upstream stream ends.

API|unknown-fields|a JSON partner intake API
Reject top-level JSON properties outside the request schema.|Ignore top-level JSON properties outside the request schema and process valid known values.
Return a schema error when a partner sends a field absent from the top-level definition.|Disable unknown-property handling that would silently discard extra root keys.|Reject an otherwise valid request if its root object includes an unexpected metadata key.
Strip unexpected properties from the root object and continue with validation of known fields.|Configure deserialization to discard unrecognized top-level fields without refusing the request.|Accept a valid partner payload containing surplus top-level properties and use only the declared fields.

API|webhook-ack|an event ingestion API
Send the final webhook acknowledgment only after the event is durably recorded.|Send the final webhook acknowledgment before enqueueing or storing the event, with no durable record at acknowledgment time.
Commit the incoming event to storage before returning HTTP 200.|Return success only after the durable queue confirms its write.|Defer the final success status until the transaction storing the event completes.
Respond with the final HTTP 200 immediately and persist the event in a background task afterward.|Acknowledge the webhook and then start the first durable enqueue operation.|Let the client observe success while the event exists only in process memory.

Business Logic|refund-base|a merchandise return service
Exclude original shipping charges from all ordinary full merchandise refunds.|Include original shipping charges in every ordinary full merchandise refund.
Compute the ordinary full refund from the merchandise amount alone.|Leave the delivery fee charged after an ordinary full return.|Credit the full item subtotal while keeping the original freight payment on the order.
Return both the merchandise and original freight charges for every ordinary full refund.|Add paid delivery fees to the amount credited on an ordinary full return.|Reverse the outgoing shipping charge as part of the standard full merchandise refund.

Business Logic|reservation-expiry|an appointment booking service
Expire unpaid holds 15 minutes after creation without extending them for activity.|Reset the 15-minute unpaid hold timer whenever the customer edits the reservation.
Keep the expiration timestamp fixed when a customer changes the booking notes.|Calculate the deadline from the creation timestamp even after a customer edits the appointment.|Release an unpaid hold 15 minutes after creation regardless of intervening updates.
Recompute the deadline from the last edit time after changing a booking field.|Give each unpaid edit another 15 minutes before releasing the slot.|Use a sliding expiry that restarts when the customer modifies their hold.

Business Logic|discount-stacking|an online checkout system
Apply at most one promotional discount per order.|Allow two eligible promotional discounts to be combined on the same order.
Choose the better eligible discount when two promotions are entered.|Decline a second promotion when the order already carries one.|Store a single applied promotion after ranking all eligible campaigns.
Deduct a qualifying seasonal discount and a qualifying loyalty promotion on the same order.|Add the savings from two eligible campaign codes to the same total.|Permit a second promotional adjustment on an order when both offers independently qualify.

Business Logic|partial-approval|a purchasing workflow
Require one approval decision for the entire purchase request and reject item-level partial acceptance.|Allow approvers to accept individual purchase items while rejecting other items in the same request.
Block purchasing all lines when the whole request is rejected.|Expose one approval action that changes every item to the same decision state.|Treat a disallowed line as grounds for declining the entire submitted request.
Authorize procurement of approved lines while leaving rejected lines closed.|Store a distinct approval result for each requested item and allow a mixed result.|Let the approver accept the laptop line while refusing the accessory line in the same request.

Business Logic|renewal-date|a fixed-term membership platform
Set a late renewal's effective date to the previous term's expiration so the renewal fills the gap.|Set a late renewal's effective date to the late payment date and leave the elapsed gap uncovered.
Backdate a late renewal to the end of the prior membership term.|Compute the new term from the previous expiry even when payment arrives after that date.|Treat a late renewal as consecutive coverage beginning when the old term ended.
Start the renewed term on the date the overdue payment settles.|Leave days between expiration and late payment outside the renewed membership term.|Anchor the new coverage term to the late checkout date without backdating.

Business Logic|credit-allocation|an accounts receivable platform
Apply an undirected payment to the oldest outstanding invoice first.|Apply an undirected payment to the newest outstanding invoice first.
Reduce the earliest issued unpaid balance before allocating funds to later invoices.|Sort open invoices by issue date ascending before assigning an unallocated receipt.|Clear the longest-standing invoice first when no invoice is named on the payment.
Assign the payment to the most recently issued unpaid invoice before older balances.|Use reverse issue-date order when allocating an undirected receipt.|Reduce the newest open invoice first when the customer does not identify an invoice.

Infrastructure|backup-region|a regulated document hosting platform
Store every backup copy within its workload's home region.|Require a backup copy in a second region as part of every backup run.
Use intra-region redundancy for the backup archive without enabling cross-region copy.|Replicate backups between availability zones within the same region.|Keep backup vault copies and recovery snapshots inside the home region.
Enable replication to a backup vault in a neighboring region for every run.|Keep the original backup at home and make a second regional copy mandatory.|Copy each backup across a regional boundary before marking the job successful.

Infrastructure|release-rollout|a container service deployment platform
Route live requests to old and new release revisions together during every upgrade.|Switch all live traffic from old to new in a single cutover, with no shared serving interval.
Send one percent of live traffic to the candidate while the old revision handles the rest.|Use progressive routing weights while both release revisions handle requests.|Keep stable and candidate backends active simultaneously during the rollout.
Warm the new revision with synthetic probes, then switch all customer traffic in one operation.|Make routing point exclusively to the current or the replacement revision throughout the upgrade.|Replace the production route atomically after preflight tests rather than exposing both revisions to live traffic.

Infrastructure|artifact-promotion|a multi-environment release pipeline
Promote the exact artifact tested in staging into production.|Build a separate production artifact after staging tests even when the source revision is unchanged.
Point production at the digest that passed staging tests.|Deploy the staging-verified container image and apply environment settings at runtime.|Copy the tested binary to the production registry without rebuilding it.
Build a new production container from the same Git revision after staging passes.|Run the packaging pipeline a second time for production and deploy its new output.|Compile a production-only binary after validating the staging build.

Infrastructure|worker-floor|an elastic background processing cluster
Keep at least one queue worker running during idle periods.|Scale the worker pool to zero whenever the queue remains idle.
Set the production autoscaler's minimum running worker count to one.|Retain one consumer even when the queue reports zero pending jobs.|Keep a warm worker online overnight when the queue is empty.
Set minimum replicas to zero and remove the final worker after the idle timeout.|Allow the entire pool to shut down when demand stays at zero.|Configure the idle scaling policy to stop the last consumer if no jobs are waiting.

Infrastructure|secret-delivery|a container workload platform
Mount runtime secrets from the external secret store as files and keep them out of environment variables.|Inject all runtime secrets as environment variables and provide no mounted secret files.
Have applications open secret values from the mounted volume at startup.|Rotate the file-backed secret volume and signal workers to reread the files.|Configure the external secret-store integration to expose keys through a mounted file path.
Define secret references in the container environment and omit the secret volume.|Read runtime credentials from process variables populated by the deployment controller.|Replace secret mounts with environment variable injection for every protected value.

Infrastructure|restore-routing|a disaster recovery platform
Keep the recovery site disconnected from live client traffic until restore verification completes.|Route live client traffic to the recovery site as soon as the restore starts, before verification.
Hold the failover routing switch until backup integrity checks and restore probes pass.|Allow only diagnostic requests at the recovery site until the restored data is verified.|Keep client traffic on the primary path while the recovery site's verification job is running.
Change the live DNS target to the recovery site when the restore begins.|Send customer requests to the recovery site while the restored data is still being verified.|Switch production routing first and run integrity checks after clients have reached the recovery site.
"""

OPERATING_ENVS = (
    "production", "staging", "preproduction", "disaster recovery", "performance testing",
)
INSTALLATIONS = (
    "the main installation", "the regional installation", "the partner installation",
    "the managed installation", "the evaluation installation", "the training installation",
)


def scenario_cards():
    for block in CARDS.strip().split("\n\n"):
        header, decisions, proposals_a, proposals_b = block.splitlines()
        category, key, domain = header.split("|")
        yield category, key, domain, decisions.split("|"), (
            proposals_a.split("|") + proposals_b.split("|")
        )


def source_for(key, spec_row):
    if spec_row:
        return "manual_specification"
    if key in ADR_URLS:
        return "github_adr_adaptation:" + ADR_URLS[key]
    return "llm_synthetic"


def make_rows():
    rows = {split: [] for split in SPLIT_COUNTS}
    all_contexts = tuple(product(INSTALLATIONS, OPERATING_ENVS))
    for index, (category, key, domain, decisions, proposals) in enumerate(scenario_cards()):
        card_position = index % 6
        split = ("train", "train", "train", "train", "validation", "test")[card_position]
        contexts = 25 if split == "train" else 30 if category == "Infrastructure" else 20
        for context_index, (installation, environment) in enumerate(all_contexts[:contexts]):
            scope = f"Scope: {environment} in {installation}."
            context = (
                f"Project domain: {domain}. "
                "Each installation and environment has an independent policy. "
                "The current decision remains binding only in its stated scope."
            )
            for proposal_index, proposal in enumerate(proposals):
                # Sample five of six contrasts in each context.
                if proposal_index == (context_index + 5) % len(proposals):
                    continue
                for active_index, active in enumerate(decisions):
                    label = int(active_index != proposal_index // 3)
                    fingerprint = f"{VERSION}/{key}/{context_index}/{active_index}/{proposal_index}"
                    identifier = hashlib.sha256(fingerprint.encode("ascii")).hexdigest()[:24]
                    spec_row = (
                        context_index == 0
                        and SPEC_EXAMPLES.get(key) == (active_index, proposal_index)
                    )
                    decision_a = f"{active} {scope}"
                    decision_b = f"{proposal} {scope}"
                    project_context = context
                    # In selected compatible rows, keep the apparent contradiction
                    # but confine the proposed change to an independent installation.
                    if label == 0 and context_index > 0 and proposal_index == context_index % 6:
                        opposite = proposals[(proposal_index + 3) % 6]
                        other_installation = INSTALLATIONS[
                            (context_index // len(OPERATING_ENVS) + 1) % len(INSTALLATIONS)
                        ]
                        decision_b = f"{opposite} Scope: {environment} in {other_installation}."
                    if spec_row:
                        decision_a, decision_b = active, proposal
                        project_context = (
                            f"Project domain: {domain}. Both decisions apply to {environment} "
                            f"in {installation}."
                        )
                    rows[split].append({
                        "id": identifier,
                        "decision_a": decision_a,
                        "decision_b": decision_b,
                        "project_context": project_context,
                        "label": label,
                        "conflict_type": category,
                        "group_id": key,
                        "source": source_for(key, spec_row),
                    })
    for index, (split, split_rows) in enumerate(rows.items()):
        if len(split_rows) != SPLIT_COUNTS[split]:
            raise ValueError(f"Incorrect size for {split}: {len(split_rows)}")
        random.Random(SEED + index).shuffle(split_rows)
    return rows


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--output-dir", type=Path, default=DIRECTORY)
    args = parser.parse_args()
    rows = make_rows()
    args.output_dir.mkdir(parents=True, exist_ok=True)
    for split, split_rows in rows.items():
        with (args.output_dir / f"{split}.csv").open("w", encoding="utf-8", newline="") as stream:
            writer = csv.DictWriter(stream, fieldnames=FIELDS, lineterminator="\n")
            writer.writeheader()
            writer.writerows(split_rows)


if __name__ == "__main__":
    main()

