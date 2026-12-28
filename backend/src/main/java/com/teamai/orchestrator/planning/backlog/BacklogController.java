package com.teamai.orchestrator.planning.backlog;

import com.teamai.orchestrator.core.application.CoreException;
import com.teamai.orchestrator.infrastructure.security.ApiProblems;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.ObjectReader;

import java.io.IOException;
import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Set;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/projects/{project}")
class BacklogController {
    private static final String BACKLOG = "/backlogs/{backlog}";
    private static final String TASK = BACKLOG + "/tasks/{task}";
    private static final int BODY_LIMIT = 256 * 1024;
    private static final Set<String> STRUCTURE = Set.of("type", "title", "description", "acceptanceCriteria",
            "parentTaskId", "priority", "sortOrder");

    private final Backlogs backlogs;
    private final ApiProblems problems;
    private final ObjectReader reader;

    BacklogController(Backlogs backlogs, ApiProblems problems, ObjectMapper json) {
        this.backlogs = backlogs;
        this.problems = problems;
        this.reader = json.readerFor(JsonNode.class).with(DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY,
                DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    }

    @PostMapping("/specifications/{spec}/decompositions")
    ResponseEntity<?> start(@PathVariable UUID project, @PathVariable UUID spec,
                            @RequestHeader("Idempotency-Key") String key, HttpServletRequest request) throws IOException {
        requireEmpty(request);
        try {
            var operation = backlogs.start(project,spec,key);
            return ResponseEntity.accepted().cacheControl(CacheControl.noStore())
                    .location(URI.create("/api/v1/projects/" + project + "/operations/" + operation.id())).body(operation);
        } catch (CoreException e) {
            if (e.status() != 429) throw e;
            return ResponseEntity.status(429).cacheControl(CacheControl.noStore()).header("Retry-After","1")
                    .contentType(MediaType.APPLICATION_PROBLEM_JSON).body(problems.body(e.status(),e.code(),e.getMessage()));
        }
    }

    @GetMapping("/backlogs")
    ResponseEntity<?> list(@PathVariable UUID project, @RequestParam(required = false) UUID specificationId,
                           @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "20") int size) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(backlogs.list(project,specificationId,page,size));
    }

    @GetMapping(BACKLOG)
    ResponseEntity<?> backlog(@PathVariable UUID project, @PathVariable UUID backlog) {
        return respond(backlogs.get(project,backlog,null));
    }

    @GetMapping(TASK)
    ResponseEntity<?> task(@PathVariable UUID project, @PathVariable UUID backlog, @PathVariable UUID task) {
        return respond(backlogs.get(project,backlog,task));
    }

    @PostMapping(path = BACKLOG + "/tasks", consumes = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<?> createTask(@PathVariable UUID project, @PathVariable UUID backlog,
                                 @RequestHeader(value = "If-Match", required = false) String match,
                                 @RequestHeader("Idempotency-Key") String key, HttpServletRequest request) throws IOException {
        return respond(backlogs.createTask(project,backlog,match,key,structure(read(request))));
    }

    @PutMapping(path = TASK, consumes = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<?> replaceTask(@PathVariable UUID project, @PathVariable UUID backlog, @PathVariable UUID task,
                                  @RequestHeader(value = "If-Match", required = false) String match, HttpServletRequest request) throws IOException {
        return respond(backlogs.replaceTask(project,backlog,task,match,structure(read(request))));
    }

    @DeleteMapping(TASK)
    ResponseEntity<?> deleteTask(@PathVariable UUID project, @PathVariable UUID backlog, @PathVariable UUID task,
                                 @RequestHeader(value = "If-Match", required = false) String match,
                                 HttpServletRequest request) throws IOException {
        requireEmpty(request);
        return respond(backlogs.deleteTask(project,backlog,task,match));
    }

    @PutMapping(path = BACKLOG + "/dependencies", consumes = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<?> dependencies(@PathVariable UUID project, @PathVariable UUID backlog,
                                   @RequestHeader(value = "If-Match", required = false) String match, HttpServletRequest request) throws IOException {
        JsonNode node = read(request);
        fields(node,Set.of("dependencies"),Set.of());
        JsonNode array = node.get("dependencies");
        if (!array.isArray() || array.size() > 1000) throw CoreException.invalid();
        var edges = new ArrayList<BacklogGraph.Edge>();
        for (JsonNode edge : array) {
            fields(edge,Set.of("blockingTaskId","blockedTaskId"),Set.of());
            edges.add(new BacklogGraph.Edge(uuid(edge.get("blockingTaskId")),uuid(edge.get("blockedTaskId"))));
        }
        return respond(backlogs.replaceEdges(project,backlog,match,edges));
    }

    @PostMapping(BACKLOG + "/validation")
    ResponseEntity<?> validate(@PathVariable UUID project, @PathVariable UUID backlog,
                               @RequestHeader(value = "If-Match", required = false) String match,
                               HttpServletRequest request) throws IOException {
        requireEmpty(request);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(backlogs.validate(project,backlog,match));
    }

    @PostMapping(path = BACKLOG + "/reviews", consumes = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<?> review(@PathVariable UUID project, @PathVariable UUID backlog,
                             @RequestHeader(value = "If-Match", required = false) String match,
                             @RequestHeader("Idempotency-Key") String key, HttpServletRequest request) throws IOException {
        var node = read(request);
        fields(node,Set.of("outcome"),Set.of("reason"));
        String outcome = string(node.get("outcome"));
        if (!Set.of("approve","reject").contains(outcome)) throw CoreException.invalid();
        String reason = node.has("reason") ? string(node.get("reason")) : null;
        if ((reason != null || outcome.equals("reject")) && !BacklogGraph.validText(reason,2000))
            throw CoreException.invalid();
        return respond(backlogs.review(project,backlog,match,key,new Backlogs.ReviewInput(outcome,reason)));
    }

    @PatchMapping(path = TASK + "/status", consumes = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<?> transition(@PathVariable UUID project, @PathVariable UUID backlog, @PathVariable UUID task,
                                 @RequestHeader(value = "If-Match", required = false) String match, HttpServletRequest request) throws IOException {
        var node = read(request);
        fields(node,Set.of("status"),Set.of());
        String status = string(node.get("status"));
        if (!Set.of("ready","in_progress","in_review","done","cancelled").contains(status)) throw CoreException.invalid();
        return respond(backlogs.transition(project,backlog,task,match,status));
    }

    @ExceptionHandler(BacklogGraph.Invalid.class)
    ResponseEntity<?> invalidGraph(BacklogGraph.Invalid error) {
        var body = new LinkedHashMap<>(problems.body(error.status(),error.code(),error.getMessage()));
        body.put("fieldErrors",List.of(java.util.Map.of("field",error.field(),"message",error.getMessage(),"code",error.code())));
        return ResponseEntity.unprocessableContent().cacheControl(CacheControl.noStore())
                .contentType(MediaType.APPLICATION_PROBLEM_JSON).body(body);
    }

    private static ResponseEntity<?> respond(Backlogs.Response response) {
        var builder = ResponseEntity.status(response.status()).cacheControl(CacheControl.noStore())
                .eTag("\"" + response.revision() + "\"");
        if (response.location() != null) builder.location(URI.create(response.location()));
        return builder.body(response.body());
    }

    private JsonNode read(HttpServletRequest request) throws IOException {
        byte[] input = request.getInputStream().readNBytes(BODY_LIMIT + 1);
        if (input.length > BODY_LIMIT) throw new CoreException(413,"PAYLOAD_TOO_LARGE","Request exceeds size limit");
        try {
            return reader.readValue(StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(input)).toString());
        } catch (JacksonException | CharacterCodingException e) {
            throw CoreException.invalid();
        }
    }

    private static void requireEmpty(HttpServletRequest request) throws IOException {
        if (request.getInputStream().read() != -1) throw CoreException.invalid();
    }

    private static void fields(JsonNode node, Set<String> required, Set<String> optional) {
        if (node == null || !node.isObject() || required.stream().anyMatch(key -> !node.has(key))
                || node.properties().stream().anyMatch(entry -> !required.contains(entry.getKey()) && !optional.contains(entry.getKey())))
            throw CoreException.invalid();
    }

    private static BacklogGraph.Structure structure(JsonNode node) {
        fields(node,STRUCTURE,Set.of("requirementReferences"));
        var references = new ArrayList<String>();
        if (node.has("requirementReferences")) {
            var array = node.get("requirementReferences");
            if (!array.isArray() || array.size() > 30) throw CoreException.invalid();
            for (JsonNode ref : array) references.add(string(ref));
        }
        String type = string(node.get("type"));
        if (!Set.of("epic","story","task").contains(type)) throw CoreException.invalid();
        var parent = node.get("parentTaskId");
        return new BacklogGraph.Structure(type,string(node.get("title")),nullableString(node.get("description")),
                nullableString(node.get("acceptanceCriteria")),parent.isNull() ? null : uuid(parent),
                integer(node.get("priority")),integer(node.get("sortOrder")),List.copyOf(references));
    }

    private static String nullableString(JsonNode node) { return node.isNull() ? null : string(node); }

    private static String string(JsonNode node) {
        if (!node.isString()) throw CoreException.invalid();
        return node.asString();
    }

    private static int integer(JsonNode node) {
        if (!node.isIntegralNumber() || !node.canConvertToInt()) throw CoreException.invalid();
        return node.asInt();
    }

    private static UUID uuid(JsonNode node) {
        String text = string(node);
        try {
            UUID id = UUID.fromString(text);
            if (!id.toString().equalsIgnoreCase(text)) throw CoreException.invalid();
            return id;
        } catch (IllegalArgumentException e) {
            throw CoreException.invalid();
        }
    }
}
