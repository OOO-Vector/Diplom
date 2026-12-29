package com.teamai.orchestrator.memory;

import com.teamai.orchestrator.core.application.CoreException;
import com.teamai.orchestrator.infrastructure.security.ApiProblems;
import com.teamai.orchestrator.operations.AssistantRateLimit;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.net.URI;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/projects/{project}/chat-sessions")
class ChatController {
    private final PrivateChats chats;
    private final ObjectMapper json;
    private final ApiProblems problems;

    ChatController(PrivateChats chats,ObjectMapper json,ApiProblems problems) {
        this.chats=chats;
        this.json=json;
        this.problems=problems;
    }

    @PostMapping(consumes=MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<?> create(@PathVariable UUID project,HttpServletRequest request) throws IOException {
        var node=MemoryRequests.read(json,request,256*1024);
        MemoryRequests.fields(node,Set.of(),Set.of("title"));
        var session=chats.create(project,node.has("title")?MemoryRequests.text(node,"title",255):null);
        return response(201).location(URI.create("/api/v1/projects/"+project+"/chat-sessions/"+session.id())).body(session);
    }

    @GetMapping
    ResponseEntity<?> list(@PathVariable UUID project,@RequestParam(defaultValue="0") int page,@RequestParam(defaultValue="20") int size) {
        return response(200).body(chats.list(project,page,size));
    }

    @GetMapping("/{session}")
    ResponseEntity<?> get(@PathVariable UUID project,@PathVariable UUID session) {
        return response(200).body(chats.get(project,session));
    }

    @GetMapping("/{session}/messages")
    ResponseEntity<?> messages(@PathVariable UUID project,@PathVariable UUID session,
                               @RequestParam(defaultValue="0") int page,@RequestParam(defaultValue="20") int size) {
        return response(200).body(chats.messages(project,session,page,size));
    }

    @PostMapping(path="/{session}/messages",consumes=MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<?> ask(@PathVariable UUID project,@PathVariable UUID session,@RequestHeader("Idempotency-Key") String key,
                          HttpServletRequest request) throws IOException {
        var node=MemoryRequests.read(json,request,256*1024);
        MemoryRequests.fields(node,Set.of("question"),Set.of("sourceIds"));
        var ids=new TreeSet<UUID>();
        if (node.has("sourceIds")) {
            var values=node.get("sourceIds");
            if (!values.isArray() || values.isEmpty() || values.size()>20) throw CoreException.invalid();
            for (var value : values) if (!ids.add(MemoryRequests.uuid(value))) throw CoreException.invalid();
        }
        var input=new PrivateChats.Question(MemoryRequests.text(node,"question",4000),List.copyOf(ids));
        var job=chats.ask(project,session,key,input);
        return response(202).location(URI.create("/api/v1/projects/"+project+"/operations/"+job.id())).body(job);
    }

    @ExceptionHandler(CoreException.class)
    ResponseEntity<?> problem(CoreException error) {
        var response=response(error.status()).contentType(MediaType.APPLICATION_PROBLEM_JSON);
        if (error.status()==429) {
            long retryAfter=error instanceof AssistantRateLimit.Limited limited ? limited.retryAfterSeconds() : 1;
            response.header("Retry-After",Long.toString(retryAfter));
        }
        return response.body(problems.body(error.status(),error.code(),error.getMessage()));
    }

    private static ResponseEntity.BodyBuilder response(int status) {
        return ResponseEntity.status(status).cacheControl(CacheControl.noStore());
    }
}
