package com.teamai.orchestrator.memory;

import com.teamai.orchestrator.core.application.CoreException;
import com.teamai.orchestrator.infrastructure.security.ApiProblems;
import com.teamai.orchestrator.operations.OperationHandler.Conflict;
import com.teamai.orchestrator.operations.Operations;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.web.bind.annotation.*;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.net.URI;
import java.util.Set;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/projects/{project}/decisions/{decision}/versions/{version}")
class DecisionWorkflowController {
    private final Operations operations;
    private final ConflictRecords conflicts;
    private final AdrReviews reviews;
    private final MemoryAccess access;
    private final MemoryCommands commands;
    private final ApiProblems problems;
    private final ObjectMapper json;
    private final TransactionTemplate read;

    DecisionWorkflowController(Operations operations,ConflictRecords conflicts,AdrReviews reviews,MemoryAccess access,
                               MemoryCommands commands,ApiProblems problems,ObjectMapper json,PlatformTransactionManager manager) {
        this.operations=operations;
        this.conflicts=conflicts;
        this.reviews=reviews;
        this.access=access;
        this.commands=commands;
        this.problems=problems;
        this.json=json;
        read=new TransactionTemplate(manager);
        read.setReadOnly(true);
        read.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
    }

    @PostMapping("/conflict-checks")
    ResponseEntity<?> start(@PathVariable UUID project,@PathVariable UUID decision,@PathVariable UUID version,
                            @RequestHeader("Idempotency-Key") String key,HttpServletRequest request) throws IOException {
        if (request.getInputStream().read()!=-1) throw CoreException.invalid();
        var proposal=new Conflict(decision,version);
        access.check(project,false);
        conflicts.statement(project,proposal);
        var operation=operations.submit(project,proposal,version,key,commands.digest(proposal));
        return response(202).location(URI.create("/api/v1/projects/"+project+"/operations/"+operation.id())).body(operation);
    }

    @GetMapping("/conflict-checks")
    ResponseEntity<?> checks(@PathVariable UUID project,@PathVariable UUID decision,@PathVariable UUID version,
                             @RequestParam(defaultValue="0") int page,@RequestParam(defaultValue="20") int size) {
        return response(200).body(read.execute(status->{
            access.check(project,false);
            var proposal=new Conflict(decision,version);
            conflicts.statement(project,proposal);
            return conflicts.list(project,proposal,page,size);
        }));
    }

    @GetMapping("/conflict-checks/{check}")
    ResponseEntity<?> check(@PathVariable UUID project,@PathVariable UUID decision,@PathVariable UUID version,@PathVariable UUID check) {
        return response(200).body(read.execute(status->{
            access.check(project,false);
            return conflicts.read(project,new Conflict(decision,version),check);
        }));
    }

    @PostMapping(path="/reviews",consumes=MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<?> review(@PathVariable UUID project,@PathVariable UUID decision,@PathVariable UUID version,
                             @RequestHeader("Idempotency-Key") String key,@RequestHeader(name="If-Match",required=false) String match,
                             HttpServletRequest request) throws IOException {
        var node=MemoryRequests.read(json,request,256*1024);
        MemoryRequests.fields(node,Set.of("outcome"),Set.of("reason","conflictCheckId","acknowledgeInsufficientContext","overrideJustification"));
        var ack=node.get("acknowledgeInsufficientContext");
        if (ack!=null && !ack.isBoolean()) throw CoreException.invalid();
        var outcome=MemoryRequests.string(node.get("outcome"));
        if (!Set.of("approve","reject","request_revision").contains(outcome)) throw CoreException.invalid();
        var input=new AdrReviews.Input(outcome,node.has("reason")?MemoryRequests.text(node,"reason",4000):null,
                node.has("conflictCheckId")?MemoryRequests.uuid(node.get("conflictCheckId")):null,ack!=null && ack.asBoolean(),
                node.has("overrideJustification")?MemoryRequests.text(node,"overrideJustification",4000):null);
        var result=reviews.review(project,new Conflict(decision,version),match,key,input);
        return response(200).eTag("\""+result.revision()+"\"").body(result.body());
    }

    @GetMapping("/reviews")
    ResponseEntity<?> reviews(@PathVariable UUID project,@PathVariable UUID decision,@PathVariable UUID version,
                              @RequestParam(defaultValue="0") int page,@RequestParam(defaultValue="20") int size) {
        return response(200).body(reviews.list(project,new Conflict(decision,version),page,size));
    }

    @ExceptionHandler(CoreException.class)
    ResponseEntity<?> problem(CoreException error) {
        var response=response(error.status()).contentType(MediaType.APPLICATION_PROBLEM_JSON);
        if (error.status()==429) response.header("Retry-After","1");
        return response.body(problems.body(error.status(),error.code(),error.getMessage()));
    }

    private static ResponseEntity.BodyBuilder response(int status) {
        return ResponseEntity.status(status).cacheControl(CacheControl.noStore());
    }
}
