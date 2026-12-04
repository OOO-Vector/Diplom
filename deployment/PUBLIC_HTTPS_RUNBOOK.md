# Public HTTPS and GitHub App acceptance

Target: `teamai-production`, `teamai-orchestrator.duckdns.org`, backend revision `5f8d28c47bca9dd0ef30afbbe42c580b5bc5cd45`. Starting point reported by the operator: DNS configured, ten containers running, edge binds to loopback, and private AI Assistant, decomposition and backlog approval accepted. The procedures below have not been run on the VM.

Local verification: a disposable loopback Compose deployment passed registration, login, authenticated SSE, GitHub authorization URL and signed fixture webhook routing with a trusted local CA. The original fixture verification HTML and local CA still worked after edge container recreation, and a missing verification file returned 404. PostgreSQL, backend and inference had no published host ports. Chromium verified the auth forms and a fixture GitHub callback exchange with the production document policy. Live GitHub consent, GitHub-originated deliveries and external HTTPS remain operator acceptance checks.

## 1. Release decision

**Hold public ingress.** For the submission deadline, use the existing private IAP session with an authorized operator and the existing acceptance evidence. An independent examiner can use that route once their access is approved and rehearsed. A public HTTPS window requires the release owner to satisfy the gate below.

| Image | Historical deployed C/H | Latest repository scan with counts C/H |
| --- | ---: | ---: |
| Backend | 0/0 | 0/0 |
| Frontend and Caddy | 0/2 | 0/2 |
| ML | 0/53 | 0/47 |
| PostgreSQL | 1/71 | 1/65 |

The right column is from the unfiltered Trivy 0.74.0 reports built on PR #92 at `229b4fa53933bcf5bd40350d033f780bd661faf4`. The release workflow for the reported backend revision has no scan artifacts. Match the four candidate and running image digests to their scan evidence or rescan before approving exposure. [Latest inspected scan run and artifacts](https://github.com/OOO-Vector/Diplom/actions/runs/47424530724) · [Reports and caveats](../docs/expertise/containerization/SECURITY.md)

- **CVE-2026-6653, PostgreSQL libxml2, Trivy Critical.** Debian lists Trixie as vulnerable with no DSA, even though it classifies the issue as minor. Private networking, scoped roles and no public SQL/XML tooling reduce exposure. A supported vendor fix or reviewed Trixie backport needs PostgreSQL 16 + pgvector, migration and clean restore verification and another scan. Hold public release until this is done or the owner explicitly approves a time-limited exception. [Debian tracker](https://security-tracker.debian.org/tracker/CVE-2026-6653)
- **CVE-2026-78661 and CVE-2026-116587, public Caddy binary, High.** The relevant code handles untrusted HTML or RSA JWKs. Neither input parser is configured in the static/reverse-proxy edge reviewed here. The module fixes are x/net v0.62.0 or later and JOSE v4.1.6 or later. JOSE v3 has no patched version. Recheck the exact binary and approve residual exposure or verify a compatible replacement through HTTPS, OAuth, webhook and SSE tests. [Go x/net advisory](https://pkg.go.dev/vuln/GO-2026-6860) · [Go JOSE advisory](https://github.com/go-jose/go-jose/security/advisories/GHSA-mgcc-cww5-fp2q)
- **Remaining High findings.** Review the raw per-package list for the running digests. The documented Trixie OpenSSL fixes reduced findings in the candidate scan. Confirm their presence before crediting the deployed images. Keep PostgreSQL and ML unexposed. Review Caddy separately as the internet-facing component, and retain the separate frontend dependency audit. [Individual findings](../docs/expertise/containerization/RELEASE_FINDINGS.md) · [Latest repository scan interpretation](../docs/expertise/containerization/SECURITY.md#candidate-scan-after-openssl-updates)

Owner approval record: owner and UTC timestamp, reviewed image IDs and scan links, accepted CVEs and exposure rationale, allowed audience and end time, compensating controls, operator and rollback trigger. Keep the existing private deployment if the record is missing, the scanner reports a new unexplained Critical, or the preflight fails.

## 2. Read-only preflight

From an authorized operator shell with `gcloud`, select the project that owns the VM. Leave firewall and VM tags unchanged during preflight.

```bash
set -euo pipefail
VM=teamai-production
HOST=teamai-orchestrator.duckdns.org
PROJECT="$(gcloud config get-value project 2>/dev/null)"
test -n "$PROJECT" && test "$PROJECT" != '(unset)'
ZONE="$(gcloud compute instances list --project="$PROJECT" --filter="name=$VM" --format='value(zone.basename())')"
test -n "$ZONE" && test "$(printf '%s\n' "$ZONE" | wc -l)" -eq 1
NETWORK="$(gcloud compute instances describe "$VM" --project="$PROJECT" --zone="$ZONE" --format='value(networkInterfaces[0].network.basename())')"
NAT_IP="$(gcloud compute instances describe "$VM" --project="$PROJECT" --zone="$ZONE" --format='value(networkInterfaces[0].accessConfigs[0].natIP)')"
test -n "$NETWORK" && test -n "$NAT_IP"
dig +short A "$HOST"
dig +short AAAA "$HOST"
gcloud compute instances network-interfaces get-effective-firewalls "$VM" \
  --project="$PROJECT" --zone="$ZONE" --network-interface=nic0
gcloud compute ssh "$VM" --project="$PROJECT" --zone="$ZONE" --tunnel-through-iap
```

Confirm the A record equals the VM external IPv4 and remove or resolve any stale AAAA before the cutover. Confirm existing ingress rules and the host firewall allow no public ports besides the approved edge ports. Keep SSH on IAP and preserve its existing rule. If using a Shared VPC, manage firewall rules in the VPC host project. [GCP firewall rules](https://cloud.google.com/firewall/docs/using-firewalls)

On the VM, use the existing deployment directory, env file, Compose project and full current profile/file list. The example uses the repository's existing production defaults with observability. Substitute only the operator-confirmed paths and project if different. Do not source the Compose env file or print interpolated configuration.

```bash
set -euo pipefail
umask 077
docker compose ls
docker ps --filter label=com.docker.compose.service=edge \
  --format '{{.Names}} {{.Label "com.docker.compose.project"}} {{.Label "com.docker.compose.project.working_dir"}} {{.Label "com.docker.compose.project.config_files"}} {{.Ports}}'
read -r -p 'Running Compose project name: ' STACK
read -r -p 'Running Compose working directory: ' STACK_DIR
read -r -e -p 'Absolute path to the existing protected Compose env file: ' LIVE_ENV
cd "$STACK_DIR"
test "${LIVE_ENV#/}" != "$LIVE_ENV" && test -r "$LIVE_ENV"
base=(docker compose --env-file "$LIVE_ENV" -p "$STACK" -f compose.yaml -f compose.production.yaml -f compose.observability.yaml --profile ml --profile observability)
"${base[@]}" config --quiet
"${base[@]}" ps
for svc in postgres backend ml-inference edge; do
  id="$("${base[@]}" ps -q "$svc")"
  test -n "$id"
  docker inspect --format 'service={{index .Config.Labels "com.docker.compose.service"}} image={{.Config.Image}} id={{.Image}} ports={{json .HostConfig.PortBindings}}' "$id"
  docker image inspect --format 'digest={{json .RepoDigests}} revision={{index .Config.Labels "org.opencontainers.image.revision"}}' "$(docker inspect --format '{{.Image}}' "$id")"
done
docker ps --filter "label=com.docker.compose.project=$STACK" --format '{{.Names}} {{.Ports}}'
sudo ss -lntup
"${base[@]}" exec -T backend sh -ec '
  test -n "$GITHUB_APP_ID" && test -n "$GITHUB_APP_CLIENT_ID" &&
  test -n "$GITHUB_APP_CLIENT_SECRET" && test -n "$GITHUB_WEBHOOK_SECRET" &&
  test -n "$GITHUB_STATE_KEY" && test -s "$GITHUB_APP_PRIVATE_KEY_FILE" &&
  test -r "$GITHUB_APP_PRIVATE_KEY_FILE"'
```

If needed, on an authorized scanning host with Trivy and the exact local images, run the following in the same shell as the applicable Compose command. Save unfiltered reports outside the repository. Review monitoring images too if their evidence is missing. A fresh scan needs a current advisory database.

```bash
SCAN="$(mktemp -d)"
for svc in postgres backend ml-inference edge; do
  image_id="$(docker inspect --format '{{.Image}}' "$("${base[@]}" ps -q "$svc")")"
  trivy image --image-src docker --scanners vuln --format json --output "$SCAN/$svc.json" "$image_id"
  jq -r --arg service "$svc" '([.Results[]?.Vulnerabilities[]?.Severity] | group_by(.) | map({key: .[0],value:length}) | from_entries) as $s | "\($service) Critical=\($s.CRITICAL // 0) High=\($s.HIGH // 0)"' "$SCAN/$svc.json"
done
```

Check that TCP 80/443 are free for cutover and PostgreSQL, backend, ML, and monitoring are either unpublished or loopback-only, with edge as the only public service. The production overlay resets database and backend publications, ML has no published host port, and Grafana binds to loopback. Preserve ML cache, all data volumes and the read-only app-key mount.

## 3. Stage the approved evaluator configuration

Before any public exposure, have a current encrypted PostgreSQL backup and matching restore evidence. Verify migration 026 against the current schema. The cutover recreates backend and edge only. The command below preserves the existing environment and creates a protected copy. Public mode permits ordinary email/password registration and application access with normal project permissions.

Install the original verification HTML from the HTTPS URL-prefix property at a durable VM path. Keep the downloaded filename and contents. Skip file installation if the same property is already verified by DNS. [Google Search Console verification](https://support.google.com/webmasters/answer/9008080)

```bash
sudo install -d -m 0755 /etc/teamai/search-console
read -r -e -p 'Path to the downloaded Google verification HTML: ' GOOGLE_FILE
GOOGLE_NAME="$(basename "$GOOGLE_FILE")"
[[ "$GOOGLE_NAME" =~ ^google[0-9a-fA-F]+\.html$ ]]
sudo install -m 0644 "$GOOGLE_FILE" "/etc/teamai/search-console/$GOOGLE_NAME"

STAGE="$(mktemp -d "$HOME/teamai-public.XXXXXXXX")"
PUBLIC_ENV="$STAGE/production.public.env"
python3 - "$LIVE_ENV" "$PUBLIC_ENV" <<'PY'
import sys
from pathlib import Path
src, dst = map(Path, sys.argv[1:])
settings = {
    "PUBLIC_HOST": "teamai-orchestrator.duckdns.org",
    "PUBLIC_ORIGIN": "https://teamai-orchestrator.duckdns.org",
    "EDGE_BIND_ADDRESS": "0.0.0.0",
    "EDGE_HTTP_PORT": "80",
    "EDGE_HTTPS_PORT": "443",
    "GITHUB_APP_REDIRECT_URI": "https://teamai-orchestrator.duckdns.org/github/callback",
    "TEAMAI_EMBEDDING_ENABLED": "false",
    "TEAMAI_LLM_ENABLED": "false",
    "TEAMAI_EVALUATOR_ENABLED": "false",
    "TEAMAI_EVALUATOR_ACTORS": "",
    "TEAMAI_OPERATIONS_MAX_ATTEMPTS": "3",
    "SEARCH_CONSOLE_DIRECTORY": "/etc/teamai/search-console",
    "TEAMAI_AI_SPEND_DAILY_MICROUSD": "0",
}
lines = [line for line in src.read_text().splitlines()
         if line.partition("=")[0].strip().removeprefix("export ").strip() not in settings]
with dst.open("x") as f:
    f.write("\n".join(lines + [f"{key}={value}" for key, value in settings.items()]) + "\n")
PY
chmod 600 "$PUBLIC_ENV"
unset PUBLIC_HOST PUBLIC_ORIGIN EDGE_BIND_ADDRESS EDGE_HTTP_PORT EDGE_HTTPS_PORT \
  GITHUB_APP_REDIRECT_URI TEAMAI_EMBEDDING_ENABLED TEAMAI_LLM_ENABLED TEAMAI_EVALUATOR_ENABLED \
  TEAMAI_EVALUATOR_ACTORS TEAMAI_OPERATIONS_MAX_ATTEMPTS SEARCH_CONSOLE_DIRECTORY \
  TEAMAI_AI_SPEND_DAILY_MICROUSD TEAMAI_AI_SPEND_EMBEDDING_MICROUSD_PER_MILLION \
  TEAMAI_AI_SPEND_INPUT_MICROUSD_PER_MILLION TEAMAI_AI_SPEND_OUTPUT_MICROUSD_PER_MILLION
public=(docker compose --env-file "$PUBLIC_ENV" -p "$STACK" -f compose.yaml -f compose.production.yaml -f compose.observability.yaml --profile ml --profile observability)
"${public[@]}" config --quiet
"${public[@]}" run --rm --no-deps --entrypoint caddy edge validate --config /etc/caddy/Caddyfile --adapter caddyfile
printf 'Rollback reference: %s\n' "$STAGE"
```

Registration permits five validated requests per client address and 30 across the backend per 60-second window. Caddy overwrites the client-address header with the socket peer. Production trusts that header only in the private-backend topology above. Keep the backend unpublished and Caddy as the public entry point. Set `APP_SECURITY_TRUST_EDGE_CLIENT_IP=false` if that topology does not hold. The limiter is in memory on the single MVP backend and resets on restart. It complements CSRF and body limits.

For approved paid interaction, edit the protected copy and set the variables below. Use the existing dedicated provider project and key. The budget and rates are whole micro-USD (1 USD = 1,000,000 micro-USD). Enter the owner-approved daily budget and current upper rates for the actual model, at least the uncached input and full output rates. Check model and prices again before any model/rate change. The example uses shell prompts to set values without placing prices or credentials into the source tree.

```bash
read -r -p 'Approved daily budget in micro-USD: ' DAILY
read -r -p 'Embedding price in micro-USD per million tokens: ' EMBEDDING
read -r -p 'Uncached generation input price in micro-USD per million tokens: ' INPUT
read -r -p 'Generation output price in micro-USD per million tokens: ' OUTPUT
for amount in "$DAILY" "$EMBEDDING" "$INPUT" "$OUTPUT"; do
  [[ "$amount" =~ ^[1-9][0-9]{0,12}$ ]] && (( amount <= 1000000000000 )) || exit 1
done
sed -i -E '/^(TEAMAI_AI_SPEND_(DAILY_MICROUSD|EMBEDDING_MICROUSD_PER_MILLION|INPUT_MICROUSD_PER_MILLION|OUTPUT_MICROUSD_PER_MILLION)|TEAMAI_EMBEDDING_ENABLED|TEAMAI_LLM_(ENABLED|DECOMPOSITION_ENABLED|ASSISTANT_ENABLED|EXPLANATION_ENABLED))=/d' "$PUBLIC_ENV"
cat >> "$PUBLIC_ENV" <<EOF
TEAMAI_AI_SPEND_DAILY_MICROUSD=$DAILY
TEAMAI_AI_SPEND_EMBEDDING_MICROUSD_PER_MILLION=$EMBEDDING
TEAMAI_AI_SPEND_INPUT_MICROUSD_PER_MILLION=$INPUT
TEAMAI_AI_SPEND_OUTPUT_MICROUSD_PER_MILLION=$OUTPUT
TEAMAI_EMBEDDING_ENABLED=true
TEAMAI_LLM_ENABLED=true
TEAMAI_LLM_DECOMPOSITION_ENABLED=true
TEAMAI_LLM_ASSISTANT_ENABLED=true
TEAMAI_LLM_EXPLANATION_ENABLED=true
EOF
"${public[@]}" config --quiet
```

Both OpenAI adapters reserve from one PostgreSQL UTC-day ledger before every outbound request, including multiple calls per job and retries. The estimate uses UTF-8 length with framing allowance for input and the configured maximum output tokens. Charges remain reserved after timeout, missing usage, failures or restart. The application estimate is separate from billing and may be conservative. Use provider hard enforcement and alerts, verify them in the provider console, and allow for billing lag. A zero production limit blocks paid requests. Existing data remains intact. Optional evaluator mode additionally requires an explicit UUID allowlist, `TEAMAI_OPERATIONS_MAX_ATTEMPTS=1` and its own lifetime admission ceiling. [Provider spend limits](https://help.openai.com/en/articles/9186755-managing-projects-in-the-api-platform)

## 4. Cutover after written approval

In the authorized GCP shell, stage a dedicated disabled IPv4 rule and unique tag, after confirming the names are unused and the firewall covers the edge VM only. Caddy uses ports 80 and 443 for automatic HTTPS. Permit only these TCP ports initially. [Automatic HTTPS](https://caddyserver.com/docs/automatic-https)

```bash
RULE=teamai-examiner-public-https
TAG=teamai-examiner-public-https
gcloud compute firewall-rules create "$RULE" --project="$PROJECT" --network="$NETWORK" \
  --direction=INGRESS --allow=tcp:80,tcp:443 --source-ranges=0.0.0.0/0 \
  --target-tags="$TAG" --disabled
gcloud compute instances add-tags "$VM" --project="$PROJECT" --zone="$ZONE" --tags="$TAG"
```

Configure the existing GitHub App. Preserve the previous settings privately for rollback and use the existing webhook secret and private key. Set the OAuth callback to `https://teamai-orchestrator.duckdns.org/github/callback` and the webhook URL to `https://teamai-orchestrator.duckdns.org/api/v1/webhooks/github`. Keep TLS verification enabled. Verify installation `188882358` can access the authorized test repository. [GitHub App settings](https://docs.github.com/en/apps/creating-github-apps/registering-a-github-app/registering-a-github-app)

From the staged VM shell, edit the protected copy to set `BACKEND_RELEASE_IMAGE` and `FRONTEND_RELEASE_IMAGE` to the approved digest-pinned images for this candidate. Keep the existing reviewed PostgreSQL and ML digests. Remove any older registration-blocking edge overlay when selecting the candidate Compose files. Pull these two reviewed images, then recreate backend and edge. This briefly interrupts traffic. Start the GCP ingress rule immediately afterward so certificate issuance can complete.

```bash
# VM shell
"${public[@]}" pull backend edge
"${public[@]}" up -d --no-deps --no-build --pull never --wait --wait-timeout 120 backend edge
"${public[@]}" ps
```

```bash
# GCP operator shell
gcloud compute firewall-rules update "$RULE" --project="$PROJECT" --no-disabled
```

If Docker or the host firewall needs an existing rule updated, follow that host's policy and allow TCP 80/443 only. Check from an external machine that Caddy presents a trusted certificate. Never accept an insecure TLS result or distribute the private Caddy CA for the public route.

## 5. Acceptance from another network

```bash
set -euo pipefail
HOST=teamai-orchestrator.duckdns.org
ORIGIN="https://$HOST"
status() { curl --silent --show-error --max-time 10 -o /dev/null -w '%{http_code}' "$@"; }
curl --silent --show-error --max-time 10 -o /dev/null -w '%{http_code} %{redirect_url}\n' "http://$HOST/"
test "$(status "$ORIGIN/")" = 200
test "$(status "$ORIGIN/github/callback")" = 200
test "$(status "$ORIGIN/api/v1/users/me")" = 401
test "$(status "$ORIGIN/actuator/health")" = 404
# A POST without CSRF must still fail. A normal registration is verified separately in the browser.
test "$(status -X POST -H "Origin: $ORIGIN" "$ORIGIN/api/v1/auth/register")" = 403
status -X POST -H 'Content-Type: application/json' --data '{}' "$ORIGIN/api/v1/webhooks/github"
```

- Check the HTTP redirect points to the HTTPS hostname. The unsigned webhook must return a rejection, never 2xx. Verify effective firewall rules and host listeners after the change. The external route is expected to expose only TCP 80/443. Keep observability through IAP.
- Register a disposable normal account and sign in, verify its project and open Analytics. Confirm authenticated SSE returns `text/event-stream` and a snapshot. Confirm the login document has CSP and HSTS, has no browser CSP errors and rejects a disallowed Origin. With the Google file method, compare `curl --fail --silent --show-error "$ORIGIN/$GOOGLE_NAME" | cmp - "$GOOGLE_FILE"` before and after recreating edge with `"${public[@]}" up -d --no-deps --force-recreate edge`. Leave the original file in place.
- For GitHub OAuth use an Owner in a disposable TeamAI project and the authorized repository. Select the existing installation, start the connection from project settings and confirm the redirect uses the exact registered callback. Complete consent and verify the project shows the correct connected repository. Visiting the callback without a code tests SPA routing only.
- Check a real signed `ping` or authorized delivery in GitHub App Recent Deliveries and verify the expected 204. Record delivery status and time without signature or body. No GitHub publication is required for routing acceptance. If explicitly requested, publish only a synthetic backlog to a designated repository and verify the resulting issues before final sign-off.
- With paid providers off, replay the prior acceptance evidence. For an approved paid window in public mode, verify one permitted workflow using the ordinary account and compare the daily reservation and provider usage. In evaluator mode only, verify that an unenrolled account cannot start paid operations.

## 6. Rollback or close the examiner window

Disable public ingress first in the authorized GCP shell and remove the temporary tag if added by this runbook. If another rule also grants TCP 80/443, stop edge immediately and investigate before restoring it.

```bash
gcloud compute firewall-rules update "$RULE" --project="$PROJECT" --disabled
gcloud compute instances remove-tags "$VM" --project="$PROJECT" --zone="$ZONE" --tags="$TAG"
```

On the VM use the original environment file and base Compose arguments from preflight. Recreate only backend and edge, using the same project and volumes. Restore the original GitHub App callback and webhook URL, or deactivate deliveries if there was no prior working route. Do not rotate credentials for a routing rollback.

```bash
"${base[@]}" up -d --no-deps --no-build --pull never --wait --wait-timeout 120 backend edge
"${base[@]}" ps
docker port "$("${base[@]}" ps -q edge)"
```

Verify loopback and IAP access and confirm the domain is no longer externally reachable. Disable temporarily enabled paid settings. For rollback while keeping the HTTPS site live, use reviewed images and preserve `SEARCH_CONSOLE_DIRECTORY`, CSP/HSTS and the email/password controls. Retain the Google file, TLS state, database and ML data volumes. Migration 026 is additive. Do not drop its table or clear reservations. Restore a backup into a separate compatible database before a planned cutover only if required. Remove the staged protected env file according to the host's secret-retention policy after evidence is captured.
