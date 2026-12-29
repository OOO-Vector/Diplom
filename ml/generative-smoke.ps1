# Sourced by smoke-compose.ps1 after disposable project, indexing and frozen ML verification.

function AssertGenerated($Operation) {
    if ($Operation.provider -ne 'openai' -or $Operation.model -notmatch '^gpt-6-luna(-\d{4}-\d{2}-\d{2})?$' -or
        $Operation.inputTokens -le 0 -or $Operation.outputTokens -le 0 -or $Operation.attempt -ne 1) {
        throw "Expected one real gpt-6-luna attempt with reported usage for $($Operation.id)."
    }
}

function PublicUsage($Operation) {
    @{
        id = $Operation.id; model = $Operation.model; provider = $Operation.provider
        inputTokens = $Operation.inputTokens; outputTokens = $Operation.outputTokens
        attempt = $Operation.attempt; durationMs = $Operation.durationMs
    }
}

AssertGenerated $op
if ($check.explanationStatus -ne 'available' -or !$check.explanation -or
    ($pair.score -ge $pair.threshold) -ne ($pair.predictedClass -eq 'conflict') -or
    ($check.result -eq 'possible_conflict') -ne ($pair.predictedClass -eq 'conflict')) {
    throw "Conflict inference and explanation did not settle consistently for $($op.id)."
}
@{ conflictOperation = PublicUsage $op; checkId = $check.id; result = $check.result
    mlVersion = $pair.modelVersion; score = $pair.score; threshold = $pair.threshold
    comparedVersionId = $pair.versionId; citationChunkId = $pair.citation.chunkId
    explanationStatus = $check.explanationStatus; initialApprovedVersionId = $approvedAdrReview.Data.id
    explanation = $check.explanation
    sourceIndex = PublicUsage $sourceOperation; bootstrapConflict = PublicUsage $firstOp
    projectId = $projectId } | ConvertTo-Json -Depth 6

$specText = 'Backup service requirements', `
    'REQ-01: Create an encrypted backup after every daily run.', `
    'REQ-02: Verify the backup checksum before recording the backup as restorable.', `
    'REQ-03: Restore verified backups on explicit operator request and confirm that all saved records are restored.', `
    'The restore flow depends on checksum verification. Checksum verification depends on backup creation.'
$specFile = Join-Path $local 'smoke-specification.txt'
$specText | Set-Content -LiteralPath $specFile -Encoding utf8NoBOM
$multipart = [Net.Http.MultipartFormDataContent]::new()
try {
    $filePart = [Net.Http.ByteArrayContent]::new([IO.File]::ReadAllBytes($specFile))
    $filePart.Headers.ContentType = [Net.Http.Headers.MediaTypeHeaderValue]::new('text/plain')
    $multipart.Add($filePart,'file','smoke-specification.txt')
    $multipart.Add([Net.Http.StringContent]::new('Disposable backup service specification'),'title')
    $specification = Api POST "$projectPath/specifications" $bearer -Multipart $multipart
} finally { $multipart.Dispose() }
$submission = Api POST "$projectPath/specifications/$($specification.Data.id)/decompositions" (Idempotent)
$decomposed = AwaitOperation ([string]$submission.Headers.Location[0])
AssertGenerated $decomposed
$backlog = Api GET $decomposed.result $bearer
$tasks = @($backlog.Data.tasks)
$edges = @($backlog.Data.dependencies)
$taskIds = @($tasks.id)
$referenced = ($tasks.requirementReferences | Out-String)
if ($backlog.Data.status -ne 'draft' -or $backlog.Data.approvedStructureRevision -or
    'epic' -notin $tasks.type -or 'story' -notin $tasks.type -or $edges.Count -lt 1 -or
    $tasks.Where({ $_.type -eq 'task' -and (!$_.acceptanceCriteria -or !$_.requirementReferences) }).Count -ne 0 -or
    $edges.Where({ $_.blockingTaskId -notin $taskIds -or $_.blockedTaskId -notin $taskIds }).Count -ne 0 -or
    @('REQ-01','REQ-02','REQ-03').Where({ $referenced -notmatch $_ }).Count -ne 0) {
    throw "Draft backlog content or traceability check failed for $($decomposed.id)."
}


$session = Api POST "$projectPath/chat-sessions" $bearer @{ title = 'Private generative smoke' }
$sessionPath = [string]$session.Headers.Location[0]
foreach ($case in @(
    @{ question = 'Which backup should be used to restore the demo database?'; expected = 'grounded' },
    @{ question = 'What is the annual EUR budget for office rent?'; expected = 'insufficient_context' }
)) {
    $request = Api POST "$sessionPath/messages" (Idempotent) @{ question = $case.question; sourceIds = @($source.id) }
    $answerOp = AwaitOperation ([string]$request.Headers.Location[0])
    AssertGenerated $answerOp
    $messages = (Api GET $answerOp.result $bearer).Data.items
    $answer = @($messages.Where({ $_.operationId -eq $answerOp.id -and $_.sender -eq 'assistant' }))
    if ($answer.Count -ne 1 -or !$answer[0].replyToMessageId -or $answer[0].answerStatus -ne $case.expected) {
        throw "Chat result or question identity mismatch for $($answerOp.id)."
    }
    $answer = $answer[0]
    $citations = @($answer.citations)
    if ($case.expected -eq 'grounded' -and
        ($answer.content -notmatch 'encrypted' -or $citations.Count -lt 1 -or
         $citations.Where({ $_.sourceId -ne $source.id -or $_.sourceVersionId -ne $sourceVersion.id }).Count -ne 0)) {
        throw "Grounded chat answer did not cite the indexed source for $($answerOp.id)."
    }
    if ($case.expected -eq 'insufficient_context' -and $citations.Count -ne 0) {
        throw "An insufficient-context answer returned citations for $($answerOp.id)."
    }
    foreach ($citation in $citations) {
        $resolved = (Api GET $citation.href $bearer).Data
        if ($resolved.chunk.id -ne $citation.chunkId) { throw 'Citation did not resolve to its exact stored chunk.' }
    }
    @{
        chatOperation = PublicUsage $answerOp; status = $answer.answerStatus; answerId = $answer.id
        questionId = $answer.replyToMessageId; citationChunkIds = @($citations | ForEach-Object { $_.chunkId })
    } | ConvertTo-Json -Depth 6
}

# Review the draft separately after the paid calls. Approving tasks can schedule new knowledge indexes.
$liveKey = $env:OPENAI_API_KEY
try {
    $env:OPENAI_API_KEY = $null
    $env:TEAMAI_EMBEDDING_ENABLED = 'false'
    RunNative docker ($compose + @('up','-d','--no-deps','backend'))
    $approvalWatch = [Diagnostics.Stopwatch]::StartNew()
    while ($true) {
        try {
            $null = Api GET '/api/v1/users/me' $bearer
            break
        } catch {
            if ($approvalWatch.Elapsed.TotalSeconds -ge 60) { throw }
            Start-Sleep -Seconds 2
        }
    }
    $null = Api POST "$($decomposed.result)/reviews" (Idempotent @{'If-Match' = [string]$backlog.Headers.ETag[0]}) @{ outcome = 'approve' }
    $approvedBacklog = (Api GET $decomposed.result $bearer).Data
    if ($approvedBacklog.status -ne 'approved' -or !$approvedBacklog.approvedBy) { throw 'The separate Owner approval did not settle.' }
} finally { $env:OPENAI_API_KEY = $liveKey }
@{ decompositionOperation = PublicUsage $decomposed; backlogId = $backlog.Data.id; taskCount = $tasks.Count
    dependencyCount = $edges.Count; initialStatus = $backlog.Data.status; reviewedStatus = $approvedBacklog.status
} | ConvertTo-Json -Depth 6
