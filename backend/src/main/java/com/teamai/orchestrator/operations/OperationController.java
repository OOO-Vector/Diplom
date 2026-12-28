package com.teamai.orchestrator.operations;

import com.teamai.orchestrator.core.application.CoreException;
import com.teamai.orchestrator.infrastructure.security.ApiProblems;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.net.URI;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/projects/{project}/operations")
class OperationController {
    private final Operations operations;
    private final ApiProblems problems;
    OperationController(Operations operations, ApiProblems problems) {
        this.operations = operations;
        this.problems = problems;
    }

    @GetMapping("/{id}")
    ResponseEntity<OperationView> get(@PathVariable UUID project, @PathVariable UUID id) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(operations.get(project,id));
    }

    @PostMapping("/{id}/retries")
    ResponseEntity<?> retry(@PathVariable UUID project, @PathVariable UUID id,
                                        @RequestHeader("Idempotency-Key") String key, HttpServletRequest request) throws java.io.IOException {
        if (request.getInputStream().read() != -1) throw CoreException.invalid();
        try {
            var accepted = operations.retry(project,id,key);
            return ResponseEntity.accepted().cacheControl(CacheControl.noStore())
                    .location(URI.create(OperationStore.path(project, accepted.id()))).body(accepted);
        } catch (CoreException e) {
            if (e.status() != 429) throw e;
            long retryAfter=e instanceof AssistantRateLimit.Limited limited ? limited.retryAfterSeconds() : 1;
            return ResponseEntity.status(429).cacheControl(CacheControl.noStore()).header("Retry-After", Long.toString(retryAfter))
                    .contentType(MediaType.APPLICATION_PROBLEM_JSON).body(problems.body(e.status(), e.code(), e.getMessage()));
        }
    }
}
