param(
    [ValidatePattern('^backend-expertise-[a-z0-9-]+$')][string]$Project = 'backend-expertise-observe',
    [int]$BackendPort = 18087,
    [int]$GrafanaPort = 13017,
    [int]$PostgresPort = 15437,
    [switch]$LeaveRunning
)

$ErrorActionPreference = 'Stop'
Set-Location (Split-Path $PSScriptRoot -Parent)
$repo = (Get-Location).Path
$work = Join-Path $repo "ml/local/$Project"
if (Test-Path "$work/compose.env") { throw 'Choose a new isolated project name for each run.' }
if (!(Test-Path 'backend/build/libs/orchestrator-0.0.1-SNAPSHOT.jar')) { throw 'Build the backend jar first.' }
if (!(Test-Path 'ml/local/nli-cache/hub')) { throw 'Prepare the reviewed NLI snapshot first.' }

function New-Credential { [Convert]::ToHexString([System.Security.Cryptography.RandomNumberGenerator]::GetBytes(32)) }
function Native([string]$Program, [string[]]$Arguments) {
    & $Program @Arguments
    if ($LASTEXITCODE -ne 0) { throw "$Program failed ($LASTEXITCODE)." }
}
function Wait-For([string]$Stage, [scriptblock]$Probe, [int]$Seconds = 120) {
    $clock = [Diagnostics.Stopwatch]::StartNew()
    do {
        try {
            $value = & $Probe
            if ($value) { return $value }
        } catch { }
        Start-Sleep -Seconds 2
    } while ($clock.Elapsed.TotalSeconds -lt $Seconds)
    throw ("Readiness deadline exceeded at stage '{0}'." -f $Stage)
}

New-Item -ItemType Directory -Force "$work/keys","$work/logs" | Out-Null
& openssl genpkey -quiet -algorithm RSA -pkeyopt rsa_keygen_bits:2048 -out "$work/keys/private.pem" 2>$null
if ($LASTEXITCODE -ne 0) { throw 'Ephemeral RSA key generation failed.' }
Native openssl @('pkey','-in',"$work/keys/private.pem",'-pubout','-out',"$work/keys/public.pem")
$token = New-Credential
$grafanaPassword = New-Credential
[IO.File]::WriteAllText("$work/metrics-token", $token)
Copy-Item 'backend/build/libs/orchestrator-0.0.1-SNAPSHOT.jar' "$work/orchestrator.jar"
$settings = [ordered]@{
    POSTGRES_CONTAINER_NAME = "$Project-postgres"
    POSTGRES_PASSWORD = New-Credential
    DB_APP_PASSWORD = New-Credential
    POSTGRES_HOST_PORT = $PostgresPort
    BACKEND_HOST_PORT = $BackendPort
    BACKEND_JAR = "$work/orchestrator.jar"
    APP_KEY_DIRECTORY = "$work/keys"
    GRAFANA_HOST_PORT = $GrafanaPort
    TEAMAI_METRICS_TOKEN = $token
    TEAMAI_METRICS_TOKEN_FILE = "$work/metrics-token"
    TEAMAI_TELEMETRY_DIR = "$work/logs"
    TEAMAI_TRACE_SAMPLE_RATE = '1'
    APP_ALLOWED_ORIGINS = 'https://localhost:3000'
    GRAFANA_ADMIN_PASSWORD = $grafanaPassword
    OPENAI_API_KEY = ''
    TEAMAI_ML_ENABLED = 'false'
    TEAMAI_EMBEDDING_ENABLED = 'false'
    TEAMAI_LLM_ENABLED = 'false'
}
if ($IsLinux) {
    $settings.BACKEND_RUN_AS = "$(id -u):$(id -g)"
    Native chmod @('0700', $work)
    # The disposable directory is traversable only by the runner. These bind mounts
    # are shared with separate non-root container UIDs.
    Native chmod @('0777', "$work/logs")
    Native chmod @('0644', "$work/metrics-token")
}
$settings.GetEnumerator() | ForEach-Object { "$($_.Key)=$($_.Value)" } |
    Set-Content "$work/compose.env" -Encoding utf8
$compose = @('compose','--env-file',"$work/compose.env",'--project-name',$Project,
    '-f','compose.yaml','-f','compose.observability.yaml','--profile','ml','--profile','observability')
$grafana = "http://127.0.0.1:$GrafanaPort"
$backend = "http://127.0.0.1:$BackendPort"
$basic = [Convert]::ToBase64String([Text.Encoding]::UTF8.GetBytes("admin:$grafanaPassword"))
$headers = @{ Authorization = "Basic $basic" }

function Proxy([string]$Path) {
    Invoke-RestMethod -Uri "$grafana/api/datasources/proxy/uid/$Path" -Headers $headers -TimeoutSec 5
}
function Internal-Get([string]$Uri) {
    $body = & docker @compose exec -T prometheus wget -qO- $Uri 2>$null
    if ($LASTEXITCODE -ne 0) { throw 'Private monitoring query failed.' }
    $body | ConvertFrom-Json
}
function Prom([string]$Query) {
    $encoded = [uri]::EscapeDataString($Query)
    (Internal-Get "http://127.0.0.1:9090/api/v1/query?query=$encoded").data.result
}

try {
    Native docker ($compose + @('config','--quiet'))
    $startup = [Diagnostics.Stopwatch]::StartNew()
    Native docker ($compose + @('up','-d','--no-build'))
    $null = Wait-For 'Prometheus targets' { (Prom 'sum(up{job=~"backend|ml"})').value[1] -eq '2' } 180
    $targetStartupSeconds = [Math]::Round($startup.Elapsed.TotalSeconds, 2)
    $null = Wait-For 'Grafana authenticated datasource' {
        (Proxy 'teamai-prometheus/api/v1/query?query=up').status -eq 'success'
    }
    $response = Invoke-WebRequest "$backend/api/v1/users/me" -SkipHttpErrorCheck -TimeoutSec 10
    if ($response.StatusCode -ne 401) { throw 'Expected an unauthorized response.' }
    $correlation = $response.Headers['X-Correlation-ID'][0]
    $line = Wait-For 'correlated backend log in Loki' {
        $filter = [uri]::EscapeDataString(('{service="backend"} |= "' + $correlation + '"'))
        $result = Proxy "teamai-loki/loki/api/v1/query_range?query=$filter&limit=5"
        @($result.data.result | ForEach-Object { $_.values } | ForEach-Object { $_ } |
            Where-Object { $_ -is [string] -and $_ -like '*request_finished*' }) | Select-Object -First 1
    }
    $record = $line | ConvertFrom-Json
    $payload = @'
import json
import sys
import urllib.request
from model_identity import MODEL
row = json.load(sys.stdin)
req = dict(model=MODEL, decisionA=row["decision_a"], decisionB=row["decision_b"],
           projectContext=row["project_context"], vectorA=row["vector_a"], vectorB=row["vector_b"])
with urllib.request.urlopen(urllib.request.Request("http://127.0.0.1:8000/predict",
     data=json.dumps(req).encode(), headers={"Content-Type": "application/json"}), timeout=12) as result:
    print(json.dumps({"status": result.status, "classification": json.load(result)["predictedClass"]}))
'@
    $result = Get-Content docs/expertise/ml/evidence/archived-challenge-pair.json -Raw |
        & docker @compose exec -T ml-inference python -c $payload
    if ($LASTEXITCODE -ne 0) { throw 'Archived ML inference failed.' }
    $prediction = $result | ConvertFrom-Json
    $null = Wait-For 'ML prediction histogram' { (Prom 'sum(teamai_ml_inference_duration_seconds_count{status="200"})').value[1] -ge 1 }
    $null = Wait-For 'ML prediction log in Loki' { (Proxy ('teamai-loki/loki/api/v1/query_range?limit=1&query=' +
            [uri]::EscapeDataString('{service="ml"} |= "ml_prediction"'))).data.result.Count -gt 0 }
    if (!$record.traceId) { throw 'The backend request log has no trace ID.' }
    $null = Wait-For 'matching Tempo trace' {
        $trace = Proxy "teamai-tempo/api/traces/$($record.traceId)"
        $trace.batches.Count -gt 0
    }
    $dashboards = Invoke-RestMethod "$grafana/api/search?type=dash-db" -Headers $headers -TimeoutSec 10
    if (@($dashboards).Count -lt 5) { throw 'Expected five provisioned dashboards.' }
    $performance = & python observability/performance.py --port $BackendPort
    $performance | Set-Content "$work/performance-result.json" -Encoding utf8
    if ($LASTEXITCODE -ne 0) { throw 'The authenticated performance pilot failed.' }
    $pool = [ordered]@{}
    foreach ($state in @('active', 'idle', 'pending')) {
        $series = Prom "max(max_over_time(hikaricp_connections_${state}[2m]))"
        if (!$series) { throw 'The database pool metric was unavailable.' }
        $pool[$state] = [double]$series.value[1]
    }
    $pool | ConvertTo-Json | Set-Content "$work/performance-pool.json" -Encoding utf8
    Native docker ($compose + @('stop','backend'))
    $null = Wait-For 'backend unavailable alert in Alertmanager' {
        Internal-Get 'http://alertmanager:9093/api/v2/alerts' |
            Where-Object { $_.labels.alertname -eq 'BackendUnavailable' -and $_.status.state -eq 'active' } |
            Select-Object -First 1
    } 150
    if ($LeaveRunning) { Native docker ($compose + @('start','backend')) }
    [ordered]@{
        backendAndMlScraped = $true
        targetStartupSeconds = $targetStartupSeconds
        backendUnavailableAlertActive = $true
        unauthorizedStatus = $response.StatusCode
        requestCorrelationId = $correlation
        backendTraceId = $record.traceId
        lokiBackendAndMl = $true
        mlPrediction = $prediction
        grafanaDashboards = @($dashboards).Count
    } | ConvertTo-Json | Tee-Object "$work/smoke-result.json"
} catch {
    $message = $_.Exception.Message
    $reason = if ($message -like "Readiness deadline exceeded at stage*") { $message }
        else { $_.Exception.GetType().Name }
    $summary = [ordered]@{ failedStage = $reason }
    try {
        $summary.targets = @((Internal-Get 'http://127.0.0.1:9090/api/v1/targets').data.activeTargets |
            ForEach-Object {
                $errorClass = if ($_.lastError -match 'status code (\d{3})') { "HTTP $($Matches[1])" }
                elseif ($_.lastError -match 'connection refused|deadline exceeded|no such host') { $Matches[0] }
                elseif ($_.lastError) { "scrape error" } else { "" }
                @{ job = $_.labels.job; health = $_.health; errorClass = $errorClass }
            })
    } catch { $summary.targets = @() }
    $summary | ConvertTo-Json -Depth 4 | Tee-Object "$work/smoke-diagnostic.json"
    throw "Monitoring smoke failed. See the sanitized stage diagnostic."
} finally {
    if (!$LeaveRunning) { Native docker ($compose + @('stop')) }
}
