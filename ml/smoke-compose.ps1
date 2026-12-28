#Requires -Version 7.4
[CmdletBinding()]
param(
    [ValidatePattern('^teamai-ml-smoke[a-z0-9-]*$')][string]$Project = 'teamai-ml-smoke',
    [ValidateRange(1024, 65535)][int]$BackendPort = 18082,
    [ValidateRange(1024, 65535)][int]$PostgresPort = 15434,
    [switch]$UseCachedNli,
    [switch]$RunLive,
    [switch]$RunGenerative
)
$ErrorActionPreference = 'Stop'
if ($RunGenerative) { $RunLive = $true }
if ($RunLive -and [string]::IsNullOrWhiteSpace($env:OPENAI_API_KEY)) {
    throw 'Set OPENAI_API_KEY in this PowerShell process before explicitly requesting -RunLive.'
}

function RunNative([string]$Program, [string[]]$CommandArgs) {
    & $Program @CommandArgs
    if ($LASTEXITCODE -ne 0) { throw "$Program exited with code $LASTEXITCODE." }
}

function Api([string]$Method, [string]$Path, [hashtable]$Headers = @{}, [hashtable]$Data, [Net.Http.MultipartFormDataContent]$Multipart) {
    if (!$Path.StartsWith('/api/v1/') -or $Path.StartsWith('//')) { throw 'Expected a local API path.' }
    $options = @{
        Uri = "$base$Path"; Method = $Method; Headers = $Headers; TimeoutSec = 10
        MaximumRedirection = 0; SkipHttpErrorCheck = $true; NoProxy = $true
    }
    if ($null -ne $Data) {
        $options.ContentType = 'application/json; charset=utf-8'
        $options.Body = $Data | ConvertTo-Json -Depth 10 -Compress
    }
    if ($null -ne $Multipart) { $options.Body = $Multipart }
    $response = Invoke-WebRequest @options
    if ([int]$response.StatusCode -ge 400) {
        $problem = $response.Content | ConvertFrom-Json
        throw "$Method $Path returned $($response.StatusCode), code=$($problem.code), correlationId=$($problem.correlationId)."
    }
    [pscustomobject]@{
        Data = if ($response.Content) { $response.Content | ConvertFrom-Json }
        Headers = $response.Headers
    }
}

function BrowserPost([string]$Path, [hashtable]$Data) {
    $csrf = Api GET '/api/v1/auth/csrf' @{ Origin = $origin }
    $cookie = $csrf.Headers['Set-Cookie'] | Where-Object { $_ -like 'csrf_token=*' } | Select-Object -First 1
    if (!$cookie -or $csrf.Data.headerName -ne 'X-CSRF-Token' -or !$csrf.Data.token) {
        throw 'Missing CSRF bootstrap token or cookie.'
    }
    # Explicit cookie transport for the isolated loopback smoke only. Browsers require HTTPS.
    Api POST $Path @{ Origin = $origin; 'X-CSRF-Token' = $csrf.Data.token; Cookie = ($cookie -split ';', 2)[0] } $Data
}

function Idempotent([hashtable]$Additional = @{}) {
    $headers = $bearer.Clone()
    $headers['Idempotency-Key'] = [guid]::NewGuid().ToString()
    foreach ($name in $Additional.Keys) { $headers[$name] = $Additional[$name] }
    $headers
}

function AwaitOperation([string]$Path) {
    $watch = [Diagnostics.Stopwatch]::StartNew()
    while ($watch.Elapsed.TotalSeconds -lt 100) {
        $op = (Api GET $Path $bearer).Data
        if ($op.status -eq 'completed') { return $op }
        if ($op.status -eq 'failed') { throw "Operation $($op.id) failed: $($op.error.code)." }
        Start-Sleep -Seconds 2
    }
    throw "Stopped polling $Path after 100 seconds."
}

function AwaitIndex([string]$ProjectPath, [string]$VersionId) {
    $watch = [Diagnostics.Stopwatch]::StartNew()
    while ($watch.Elapsed.TotalSeconds -lt 100) {
        $sources = (Api GET "$ProjectPath/knowledge-sources?sourceType=decision" $bearer).Data
        $version = $sources.items.latestVersion | Where-Object { $_.provenance.decisionVersionId -eq $VersionId }
        if ($version.indexStatus -eq 'indexed') { return }
        if ($version.indexStatus -eq 'failed') { throw "Indexing failed for decision version $VersionId." }
        Start-Sleep -Seconds 2
    }
    throw "Decision version $VersionId did not index within 100 seconds."
}

Push-Location (Split-Path -Parent $PSScriptRoot)
$previousEmbedding = $env:TEAMAI_EMBEDDING_ENABLED
$previousJar = $env:BACKEND_JAR
$liveSettings = @{
    TEAMAI_LLM_ENABLED='true'; TEAMAI_LLM_DECOMPOSITION_ENABLED='true'; TEAMAI_LLM_ASSISTANT_ENABLED='true'
    TEAMAI_LLM_EXPLANATION_ENABLED='true'; TEAMAI_LLM_MODEL='gpt-6-luna'; TEAMAI_LLM_REASONING_EFFORT='none'
    TEAMAI_LLM_DECOMPOSITION_INPUT_BYTES='8000'; TEAMAI_LLM_DECOMPOSITION_OUTPUT_TOKENS='4000'
    TEAMAI_LLM_ASSISTANT_INPUT_BYTES='8000'; TEAMAI_LLM_ASSISTANT_OUTPUT_TOKENS='800'
    TEAMAI_LLM_EXPLANATION_INPUT_BYTES='16000'; TEAMAI_LLM_EXPLANATION_OUTPUT_TOKENS='800'
    TEAMAI_OPERATIONS_MAX_ATTEMPTS='1'
}
$previousSettings = @{}
try {
    if ($RunGenerative) {
        foreach ($name in $liveSettings.Keys) {
            $previousSettings[$name] = [Environment]::GetEnvironmentVariable($name,'Process')
            [Environment]::SetEnvironmentVariable($name,$liveSettings[$name],'Process')
        }
    }
    $local = Join-Path $PSScriptRoot "local/$Project"
    $keys = Join-Path $local 'keys'
    New-Item -ItemType Directory -Force $keys | Out-Null
    $envFile = Join-Path $local 'compose.env'
    $origin = "https://localhost:$BackendPort"
    $base = "http://127.0.0.1:$BackendPort"
    if (!(Test-Path -LiteralPath $envFile)) {
        $password1 = [Convert]::ToHexString([Security.Cryptography.RandomNumberGenerator]::GetBytes(24))
        $password2 = [Convert]::ToHexString([Security.Cryptography.RandomNumberGenerator]::GetBytes(24))
        @(
            "POSTGRES_PASSWORD=$password1", "DB_APP_PASSWORD=$password2",
            "POSTGRES_CONTAINER_NAME=$Project-postgres", "POSTGRES_HOST_PORT=$PostgresPort",
            "BACKEND_HOST_PORT=$BackendPort", "APP_ALLOWED_ORIGINS=$origin",
            "APP_KEY_DIRECTORY=./ml/local/$Project/keys", 'ML_NLI_CACHE=./ml/local/nli-cache'
        ) | Set-Content -LiteralPath $envFile -Encoding utf8NoBOM
    } elseif (!(Select-String -Quiet -LiteralPath $envFile -Pattern "^BACKEND_HOST_PORT=$BackendPort$") -or
              !(Select-String -Quiet -LiteralPath $envFile -Pattern "^POSTGRES_HOST_PORT=$PostgresPort$")) {
        throw 'Use the same ports on repeat runs, or choose another isolated project name.'
    }

    $privateKey = Join-Path $keys 'private.pem'
    $publicKey = Join-Path $keys 'public.pem'
    if (!(Test-Path -LiteralPath $privateKey) -and !(Test-Path -LiteralPath $publicKey)) {
        $rsa = [Security.Cryptography.RSA]::Create(2048)
        try {
            [IO.File]::WriteAllText($privateKey, $rsa.ExportPkcs8PrivateKeyPem())
            [IO.File]::WriteAllText($publicKey, $rsa.ExportSubjectPublicKeyInfoPem())
        } finally { $rsa.Dispose() }
    }
    if (!(Test-Path -LiteralPath $privateKey) -or !(Test-Path -LiteralPath $publicKey)) {
        throw 'The isolated Compose project has an incomplete key pair.'
    }

    New-Item -ItemType Directory -Force 'ml/local/nli-cache' | Out-Null
    $cache = (Resolve-Path 'ml/local/nli-cache').Path
    if (!$UseCachedNli) {
        RunNative docker @('build','--target','base','-t','team-ai-ml-base:exp15','ml')
        RunNative docker @('run','--rm','-e','HF_HOME=/cache','-e','HF_HUB_DISABLE_XET=1',
            '--mount',"type=bind,source=$cache,target=/cache",'team-ai-ml-base:exp15','python','prefetch_nli.py')
    }
    Push-Location backend
    try { RunNative '.\gradlew.bat' @('bootJar','--console=plain') } finally { Pop-Location }

    $env:TEAMAI_EMBEDDING_ENABLED = if ($RunLive) { 'true' } else { 'false' }
    $compose = @('compose','--env-file',$envFile,'--project-name',$Project,'--profile','ml')
    $env:BACKEND_JAR = "./ml/local/$Project/orchestrator.jar"
    RunNative docker ($compose + @('stop','backend'))
    Copy-Item -LiteralPath 'backend/build/libs/orchestrator-0.0.1-SNAPSHOT.jar' -Destination $env:BACKEND_JAR -Force
    RunNative docker ($compose + @('up','-d','--build','--wait','--wait-timeout','180'))
    $build = "from pathlib import Path; from runtime import production_predictor; production_predictor(Path('/app')); print('Offline EXP-15 and pinned NLI passed')"
    RunNative docker @('run','--rm','--network','none','--mount',
        "type=bind,source=$cache,target=/cache/huggingface,readonly",'team-ai-ml:exp15','python','-c',$build)
    $registry = "SELECT version || '|' || configuration_revision FROM ml_models WHERE is_active AND version='2cf3734af56d1ce76156' AND artifact_sha256='ccb67bb7ed841df77e7021059a349fbb8fe373fca2f1c70b3ae403eaee7be59d' AND training_config->>'bundleSha256'='94b0c1ae6b4d3105c496b8911156b5193ba39b367f3e20d85cd84059ce68a16a'"
    $activeQuery = $compose + @('exec','-T','postgres','psql','-X','-At','-v','ON_ERROR_STOP=1','-U','team_ai_admin','-d','team_ai_db','-c',$registry)

    $watch = [Diagnostics.Stopwatch]::StartNew()
    while ($true) {
        try {
            $null = Api GET '/api/v1/auth/csrf' @{ Origin = $origin }
            break
        } catch {
            if ($watch.Elapsed.TotalSeconds -ge 60) { throw }
            Start-Sleep -Seconds 2
        }
    }

    $register = @('ml/register_model.py','--env-file',$envFile,'--project-name',$Project)
    RunNative python $register
    $active = RunNative docker $activeQuery
    if ($active -notmatch '^2cf3734af56d1ce76156\|[1-9]\d*$') { throw 'Expected exact active registry record.' }
    RunNative python $register
    if ((RunNative docker $activeQuery) -ne $active) { throw 'Idempotent registration changed the configuration revision.' }
    "Active EXP-15 identity and registration revision verified: $active."

    $email = "ml-smoke-$([guid]::NewGuid().ToString('N'))@example.com"
    $login = @{
        email = $email; password = [Convert]::ToHexString([Security.Cryptography.RandomNumberGenerator]::GetBytes(24))
    }
    $null = BrowserPost '/api/v1/auth/register' ($login + @{ displayName = 'ML Smoke Owner' })
    $signin = BrowserPost '/api/v1/auth/login' $login
    if (!$signin.Data.accessToken) { throw 'Login returned no bearer access token.' }
    $bearer = @{ Authorization = "Bearer $($signin.Data.accessToken)" }
    $null = Api GET '/api/v1/users/me' $bearer
    'Owner registration, CSRF/Origin login and bearer authentication passed over isolated loopback.'
    if (!$RunLive) {
        'Live OpenAI embeddings and conflict check skipped. Rerun with an authorized key and -RunLive.'
        return
    }

    $projectId = (Api POST '/api/v1/projects' $bearer @{ name = 'EXP-15 live smoke' }).Data.id
    $projectPath = "/api/v1/projects/$projectId"
    $sourceResponse = Api POST "$projectPath/knowledge-sources" (Idempotent) @{
        title = 'Demo runtime requirements'
        text = 'The demo database contains disposable records. Restore from the last successful encrypted local backup.'
    }
    $source = $sourceResponse.Data
    $sourceVersion = $source.latestVersion
    $sourceOperation = AwaitOperation "$projectPath/operations/$($sourceVersion.indexOperationId)"
    if ($sourceOperation.inputTokens -le 0) { throw 'OpenAI indexing did not report input token usage.' }

    $adr = @{
        title = 'Local backup policy'; context = 'The demo database needs a repeatable, reversible backup policy.'
        decision = 'Write an encrypted backup to the private data volume after each daily run.'
        rationale = 'Enable recovery after interruption.'
        sourceReferences = @(@{ sourceId = $source.id; sourceVersionId = $sourceVersion.id })
    }
    $first = Api POST "$projectPath/decisions" (Idempotent) $adr
    $firstPath = [string]$first.Headers.Location[0]
    $firstStarted = Api POST "$firstPath/conflict-checks" (Idempotent)
    $firstOp = AwaitOperation ([string]$firstStarted.Headers.Location[0])
    $firstCheck = (Api GET $firstOp.result $bearer).Data
    if ($firstCheck.result -ne 'insufficient_context') { throw 'Expected an empty approved ADR set.' }
    $decision = Api GET "$projectPath/decisions/$($first.Data.decisionId)" $bearer
    $approvedAdrReview = Api POST "$firstPath/reviews" (Idempotent @{'If-Match' = [string]$decision.Headers.ETag[0]}) @{
        outcome = 'approve'; conflictCheckId = $firstCheck.id; acknowledgeInsufficientContext = $true
    }
    AwaitIndex $projectPath $first.Data.id

    $adr.title = 'Alternative backup policy'
    $adr.decision = 'Remove local backups after each daily run and retain no restorable copy.'
    $second = Api POST "$projectPath/decisions" (Idempotent) $adr
    $secondPath = [string]$second.Headers.Location[0]
    $started = Api POST "$secondPath/conflict-checks" (Idempotent)
    $op = AwaitOperation ([string]$started.Headers.Location[0])
    $check = (Api GET $op.result $bearer).Data
    $pair = @($check.evidence)[0]
    if ($check.result -notin @('possible_conflict','no_conflict') -or $check.freshness -ne 'current' -or
        @($check.evidence).Count -ne 1 -or $pair.versionId -ne $first.Data.id -or
        $pair.modelVersion -ne '2cf3734af56d1ce76156' -or $pair.featureSchemaVersion -ne 'semantic-interaction-301-v1' -or
        $pair.threshold -ne 0.36858537793159485 -or $op.inputTokens -le 0 -or (!$RunGenerative -and $null -ne $op.outputTokens)) {
        throw 'Live result did not have the expected frozen identity, evidence or reported token usage.'
    }
    if ($RunGenerative) {
        . (Join-Path $PSScriptRoot 'generative-smoke.ps1')
        return
    }
    [pscustomobject]@{
        operationId = $op.id; checkId = $check.id; result = $check.result; evidenceVersionId = $pair.versionId
        modelVersion = $pair.modelVersion; score = $pair.score; inputTokens = $op.inputTokens
        outputTokens = $op.outputTokens; explanationStatus = $check.explanationStatus
    }
} finally {
    foreach ($name in $previousSettings.Keys) { [Environment]::SetEnvironmentVariable($name,$previousSettings[$name],'Process') }
    $env:TEAMAI_EMBEDDING_ENABLED = $previousEmbedding
    $env:BACKEND_JAR = $previousJar
    Pop-Location
}
