package com.teamai.orchestrator.analytics;

import com.teamai.orchestrator.core.application.ProjectAccess;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.util.UUID;

@RestController
@RequestMapping("/api/v1/projects/{projectId}/analytics")
class AnalyticsController {
    private final ProjectAccess access;
    private final AnalyticsReadModel read;
    private final AnalyticsSubscriptions streams;

    AnalyticsController(ProjectAccess access,AnalyticsReadModel read,AnalyticsSubscriptions streams) {
        this.access=access;
        this.read=read;
        this.streams=streams;
    }

    @GetMapping(produces=MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<AnalyticsSnapshot> snapshot(@PathVariable UUID projectId,@RequestParam String from,@RequestParam String to) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(read.snapshot(projectId,access.actor(),AnalyticsWindow.parse(from,to)));
    }

    @GetMapping(path="/events",produces=MediaType.TEXT_EVENT_STREAM_VALUE)
    ResponseEntity<SseEmitter> events(@PathVariable UUID projectId,@RequestParam String from,@RequestParam String to,
                                     @RequestHeader(name="Last-Event-ID",required=false) String cursor,
                                     JwtAuthenticationToken authentication) {
        var stream=streams.subscribe(projectId,access.actor(),authentication.getToken().getExpiresAt(),
                AnalyticsWindow.parse(from,to),cursor);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).header("X-Accel-Buffering","no")
                .contentType(MediaType.TEXT_EVENT_STREAM).body(stream);
    }
}
