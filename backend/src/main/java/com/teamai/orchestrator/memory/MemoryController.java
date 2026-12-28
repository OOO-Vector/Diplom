package com.teamai.orchestrator.memory;

import com.teamai.orchestrator.core.application.CoreException;
import com.teamai.orchestrator.infrastructure.security.ApiProblems;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.net.URI;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/projects/{project}")
class MemoryController {
    private static final String SOURCES="/knowledge-sources";
    private static final String SOURCE=SOURCES+"/{source}";
    private static final String SOURCE_VERSION=SOURCE+"/versions/{version}";
    private static final String DECISIONS="/decisions";
    private static final String DECISION=DECISIONS+"/{decision}";
    private static final String KEY="Idempotency-Key";
    private final Knowledge knowledge;
    private final Decisions decisions;
    private final ObjectMapper json;
    private final ApiProblems problems;

    MemoryController(Knowledge knowledge,Decisions decisions,ObjectMapper json,ApiProblems problems) {
        this.knowledge=knowledge; this.decisions=decisions; this.json=json; this.problems=problems;
    }

    @GetMapping(SOURCES)
    ResponseEntity<?> sources(@PathVariable UUID project,@RequestParam(required=false) String sourceType,
            @RequestParam(defaultValue="0") int page,@RequestParam(defaultValue="20") int size) {
        return noStore(200).body(knowledge.list(project,sourceType,page,size));
    }

    @PostMapping(path=SOURCES,consumes=MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<?> createSource(@PathVariable UUID project,@RequestHeader(KEY) String key,HttpServletRequest request) throws IOException {
        var document=MemoryRequests.document(MemoryRequests.read(json,request,1024*1024));
        return created(knowledge.create(project,key,document));
    }

    @GetMapping(SOURCE)
    ResponseEntity<?> source(@PathVariable UUID project,@PathVariable UUID source) {
        return noStore(200).body(knowledge.get(project,source));
    }

    @GetMapping(SOURCE+"/versions")
    ResponseEntity<?> sourceVersions(@PathVariable UUID project,@PathVariable UUID source,
            @RequestParam(defaultValue="0") int page,@RequestParam(defaultValue="20") int size) {
        return noStore(200).body(knowledge.versions(project,source,page,size));
    }

    @GetMapping(SOURCE_VERSION)
    ResponseEntity<?> sourceVersion(@PathVariable UUID project,@PathVariable UUID source,@PathVariable UUID version,
                                    @RequestParam(required=false) UUID chunkId) {
        return noStore(200).body(knowledge.detail(project,source,version,chunkId));
    }

    @PostMapping(SOURCE_VERSION+"/indexing-operations")
    ResponseEntity<?> index(@PathVariable UUID project,@PathVariable UUID source,@PathVariable UUID version,
                            @RequestHeader(KEY) String key,HttpServletRequest request) throws IOException {
        if (request.getInputStream().read()!=-1) throw CoreException.invalid();
        var op=knowledge.index(project,source,version,key);
        return noStore(202).location(URI.create("/api/v1/projects/"+project+"/operations/"+op.id())).body(op);
    }

    @PostMapping(path=DECISIONS,consumes=MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<?> createDecision(@PathVariable UUID project,@RequestHeader(KEY) String key,HttpServletRequest request) throws IOException {
        var proposal=MemoryRequests.proposal(MemoryRequests.read(json,request,256*1024));
        return created(decisions.create(project,key,proposal));
    }

    @GetMapping(DECISIONS)
    ResponseEntity<?> decisions(@PathVariable UUID project,@RequestParam(defaultValue="false") boolean currentOnly,
            @RequestParam(defaultValue="0") int page,@RequestParam(defaultValue="20") int size) {
        return noStore(200).body(decisions.list(project,currentOnly,page,size));
    }

    @GetMapping(DECISION)
    ResponseEntity<?> decision(@PathVariable UUID project,@PathVariable UUID decision) {
        var result=decisions.get(project,decision);
        return noStore(200).eTag("\""+result.revision()+"\"").body(result);
    }

    @PostMapping(path=DECISION+"/versions",consumes=MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<?> append(@PathVariable UUID project,@PathVariable UUID decision,@RequestHeader(KEY) String key,
            @RequestHeader(name="If-Match",required=false) String match,HttpServletRequest request) throws IOException {
        var proposal=MemoryRequests.proposal(MemoryRequests.read(json,request,256*1024));
        return created(decisions.append(project,decision,match,key,proposal));
    }

    @GetMapping(DECISION+"/versions")
    ResponseEntity<?> decisionVersions(@PathVariable UUID project,@PathVariable UUID decision,
            @RequestParam(defaultValue="0") int page,@RequestParam(defaultValue="20") int size) {
        return noStore(200).body(decisions.versions(project,decision,page,size));
    }

    @GetMapping(DECISION+"/versions/{version}")
    ResponseEntity<?> decisionVersion(@PathVariable UUID project,@PathVariable UUID decision,@PathVariable UUID version) {
        return noStore(200).body(decisions.getVersion(project,decision,version));
    }

    @ExceptionHandler(CoreException.class)
    ResponseEntity<?> problem(CoreException error) {
        var response=noStore(error.status()).contentType(MediaType.APPLICATION_PROBLEM_JSON);
        if (error.status()==429) response.header("Retry-After","1");
        return response.body(problems.body(error.status(),error.code(),error.getMessage()));
    }

    private static ResponseEntity<?> created(MemoryCommands.Response result) {
        return noStore(201).location(URI.create(result.location())).body(result.body());
    }

    private static ResponseEntity.BodyBuilder noStore(int status) {
        return ResponseEntity.status(status).cacheControl(CacheControl.noStore());
    }
}
