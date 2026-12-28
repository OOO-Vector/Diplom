package com.teamai.orchestrator.github;

import com.teamai.orchestrator.core.application.CoreException;
import com.teamai.orchestrator.infrastructure.security.ApiProblems;
import com.teamai.orchestrator.operations.OperationView;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.net.URI;
import java.util.ArrayList;
import java.util.Set;
import java.util.UUID;

import static com.teamai.orchestrator.github.GitHubRequests.*;

@RestController
@RequestMapping("/api/v1/projects/{project}/github")
class GitHubController {
    private static final String IF_MATCH="If-Match";
    private static final String IDEMPOTENCY="Idempotency-Key";
    private final GitHubConnections connections;
    private final GitHubPublications publications;
    private final ObjectMapper json;
    private final ApiProblems problems;

    GitHubController(GitHubConnections connections,GitHubPublications publications,ObjectMapper json,ApiProblems problems) {
        this.connections=connections;
        this.publications=publications;
        this.json=json;
        this.problems=problems;
    }

    @PostMapping(path="/authorizations",consumes=MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<?> authorize(@PathVariable UUID project,@RequestHeader(name=IF_MATCH,required=false) String match,
                                HttpServletRequest request) throws IOException {
        var input=input(request);
        fields(input,Set.of("intent","installationId","repositoryId"),Set.of());
        String intent=string(input.get("intent"));
        if (!intent.equals("connect") && !intent.equals("replace")) throw CoreException.invalid();
        return noStore(200).body(connections.begin(project,intent,decimal(input.get("installationId")),decimal(input.get("repositoryId")),match));
    }

    @GetMapping("/connection")
    ResponseEntity<?> connection(@PathVariable UUID project) {
        var view=connections.read(project);
        return noStore(200).eTag(tag(view.revision())).body(view);
    }

    @PostMapping(path="/connection",consumes=MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<?> connect(@PathVariable UUID project,@RequestHeader(IDEMPOTENCY) String key,
                              HttpServletRequest request) throws IOException {
        return complete(project,"connect",null,key,input(request));
    }

    @PutMapping(path="/connection",consumes=MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<?> replace(@PathVariable UUID project,@RequestHeader(name=IF_MATCH,required=false) String match,
                              @RequestHeader(IDEMPOTENCY) String key,HttpServletRequest request) throws IOException {
        return complete(project,"replace",match,key,input(request));
    }

    private ResponseEntity<?> complete(UUID project,String intent,String match,String key,JsonNode input) {
        fields(input,Set.of("state","code"),Set.of());
        var result=connections.complete(project,intent,match,key,string(input.get("code")),string(input.get("state")));
        var response=noStore(result.status());
        if (result.status()>=400) return response.contentType(MediaType.APPLICATION_PROBLEM_JSON).body(result.body());
        if (result.status()==201) response.location(URI.create(projectPath(project)+"/github/connection"));
        return response.eTag(tag(result.body().get("revision").asInt())).body(result.body());
    }

    @DeleteMapping("/connection")
    ResponseEntity<?> disconnect(@PathVariable UUID project,@RequestHeader(name=IF_MATCH,required=false) String match) {
        connections.disconnect(project,match);
        return noStore(204).build();
    }

    @PostMapping(path="/publications",consumes=MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<?> publish(@PathVariable UUID project,@RequestHeader(name=IF_MATCH,required=false) String match,
                              @RequestHeader(IDEMPOTENCY) String key,HttpServletRequest request) throws IOException {
        var input=input(request);
        fields(input,Set.of("backlogId","taskIds"),Set.of());
        var tasks=input.get("taskIds");
        if (!tasks.isArray() || tasks.size()<1 || tasks.size()>100) throw CoreException.invalid();
        var ids=new ArrayList<UUID>();
        for (var item : tasks) ids.add(uuid(string(item)));
        return accepted(project,publications.publish(project,uuid(string(input.get("backlogId"))),ids,match,key));
    }

    @GetMapping("/publications/{publication}")
    ResponseEntity<?> publication(@PathVariable UUID project,@PathVariable UUID publication) {
        return noStore(200).body(publications.read(project,publication));
    }

    @GetMapping("/issue-mappings")
    ResponseEntity<?> mappings(@PathVariable UUID project,@RequestParam(required=false) UUID backlogId,
                               @RequestParam(defaultValue="0") int page,@RequestParam(defaultValue="20") int size) {
        return noStore(200).body(publications.mappings(project,backlogId,page,size));
    }

    @PostMapping(path="/reconciliations",consumes=MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<?> reconcile(@PathVariable UUID project,@RequestHeader(IDEMPOTENCY) String key,
                                HttpServletRequest request) throws IOException {
        var input=input(request);
        fields(input,Set.of(),Set.of("publicationId"));
        UUID publication=input.has("publicationId")?uuid(string(input.get("publicationId"))):null;
        return accepted(project,publications.reconcile(project,publication,key));
    }

    @ExceptionHandler(CoreException.class)
    ResponseEntity<?> problem(CoreException error) {
        var response=noStore(error.status()).contentType(MediaType.APPLICATION_PROBLEM_JSON);
        if (error.status()==429) response.header("Retry-After","1");
        return response.body(problems.body(error.status(),error.code(),error.getMessage()));
    }

    private JsonNode input(HttpServletRequest request) throws IOException { return parse(json,read(request,256*1024)); }
    private static String tag(int revision) { return "\""+revision+"\""; }
    private static ResponseEntity.BodyBuilder noStore(int status) { return ResponseEntity.status(status).cacheControl(CacheControl.noStore()); }
    private static String projectPath(UUID project) { return "/api/v1/projects/"+project; }
    private static ResponseEntity<?> accepted(UUID project,OperationView op) {
        return noStore(202).location(URI.create(projectPath(project)+"/operations/"+op.id())).body(op);
    }
}
