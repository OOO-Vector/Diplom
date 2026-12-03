package com.teamai.orchestrator.github;

import com.teamai.orchestrator.core.application.CoreException;
import com.teamai.orchestrator.infrastructure.security.ApiProblems;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.access.intercept.AuthorizationFilter;
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.filter.OncePerRequestFilter;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.security.MessageDigest;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;

import static com.teamai.orchestrator.github.GitHubRequests.*;
import static com.teamai.orchestrator.github.GitHubScope.*;

@RestController
class GitHubWebhook {
    static final String PATH="/api/v1/webhooks/github";
    private static final String BODY=GitHubWebhook.class.getName()+".verifiedBody";
    private final ObjectMapper json;
    private final Deliveries deliveries;

    GitHubWebhook(ObjectMapper json,Deliveries deliveries) {
        this.json=json;
        this.deliveries=deliveries;
    }

    @PostMapping(PATH)
    ResponseEntity<Void> receive(HttpServletRequest request) {
        String event=request.getHeader("X-GitHub-Event");
        String delivery=request.getHeader("X-GitHub-Delivery");
        if (event==null || !event.matches("[a-z][a-z0-9_]{0,79}") || delivery==null) throw CoreException.invalid();
        var body=(byte[])request.getAttribute(BODY);
        if (body==null) throw problem(401,"INVALID_SIGNATURE","Invalid GitHub webhook signature");
        deliveries.accept(uuid(delivery),event,GitHubSecrets.digest(body),()->decode(event,body));
        return ResponseEntity.noContent().cacheControl(CacheControl.noStore()).build();
    }

    private Change decode(String event,byte[] body) {
        var node=parse(json,body);
        var action=node.path("action").asString("");
        if (!event.equals("issues") || !Set.of("opened","closed","reopened","edited").contains(action)) return null;
        long repository=number(node.path("repository").path("id"));
        long installation=number(node.path("installation").path("id"));
        var issue=node.path("issue");
        String state=issue.path("state").asString("");
        if (!Set.of("open","closed").contains(state)) throw CoreException.invalid();
        try {
            Instant updated=Instant.parse(issue.path("updated_at").asString(""));
            return new Change(repository,installation,number(issue.path("id")),state,updated);
        } catch (DateTimeParseException e) {
            throw CoreException.invalid();
        }
    }

    record Change(long repository,long installation,long issue,String state,Instant updatedAt) {}

    @Service
    static class Deliveries {
        private final JdbcTemplate db;
        Deliveries(JdbcTemplate db) { this.db=db; }

        @Transactional
        public void accept(UUID id,String event,byte[] digest,Supplier<Change> decode) {
            if (db.update("""
                    INSERT INTO github_webhook_deliveries(delivery_id,event_name,content_digest)
                    VALUES (?,?,?) ON CONFLICT DO NOTHING
                    """,id,event,digest)==0) {
                var previous=db.queryForObject("SELECT content_digest FROM github_webhook_deliveries WHERE delivery_id=?",byte[].class,id);
                var formerEvent=db.queryForObject("SELECT event_name FROM github_webhook_deliveries WHERE delivery_id=?",String.class,id);
                if (!event.equals(formerEvent) || !MessageDigest.isEqual(digest,previous)) throw conflict("DELIVERY_ID_CONFLICT");
                return;
            }
            Change change=decode.get();
            if (change==null) return;
            var projects=db.query("""
                    SELECT project_id FROM github_connections WHERE current_connection AND status='active'
                        AND verified_at IS NOT NULL AND repository_id=? AND installation_id=? ORDER BY project_id
                    """,(r,n)->r.getObject(1,UUID.class),change.repository,change.installation);
            for (var project : projects) {
                db.query("SELECT id FROM projects WHERE id=? FOR UPDATE",(r,n)->r.getObject(1,UUID.class),project);
                db.update("""
                        UPDATE github_issues i SET remote_state=?,remote_updated_at=?,sync_status='synced',
                           last_error=NULL,last_synced_at=clock_timestamp(),updated_at=clock_timestamp()
                        FROM projects p, github_connections c
                        WHERE p.id=? AND p.status='active' AND c.project_id=p.id AND c.current_connection AND c.status='active'
                          AND c.verified_at IS NOT NULL AND c.repository_id=? AND c.installation_id=?
                          AND i.project_id=p.id AND i.github_issue_id=? AND i.creation_state='confirmed'
                          AND EXISTS(SELECT 1 FROM github_connections original WHERE original.id=i.connection_id
                             AND original.project_id=p.id AND original.repository_id=c.repository_id)
                          AND (i.remote_updated_at IS NULL OR i.remote_updated_at<=?)
                        """,change.state,Timestamp.from(change.updatedAt),project,change.repository,change.installation,
                        change.issue,Timestamp.from(change.updatedAt));
            }
        }
    }

    @Configuration(proxyBeanMethods=false)
    static class Security {
        @Bean @Order(0)
        SecurityFilterChain githubWebhook(HttpSecurity http,GitHubSecrets secrets,ApiProblems problems) throws Exception {
            return http.securityMatcher(PathPatternRequestMatcher.withDefaults().matcher(HttpMethod.POST,PATH))
                    .csrf(c->c.disable()).formLogin(c->c.disable()).httpBasic(c->c.disable()).logout(c->c.disable())
                    .requestCache(c->c.disable()).sessionManagement(c->c.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                    .authorizeHttpRequests(c->c.anyRequest().permitAll())
                    .addFilterAfter(new Gate(secrets,problems),AuthorizationFilter.class).build();
        }
    }

    private static final class Gate extends OncePerRequestFilter {
        private final GitHubSecrets secrets;
        private final ApiProblems problems;

        private Gate(GitHubSecrets secrets,ApiProblems problems) {
            this.secrets=secrets;
            this.problems=problems;
        }

        @Override protected void doFilterInternal(HttpServletRequest request,HttpServletResponse response,FilterChain chain)
                throws IOException,ServletException {
            try {
                if (request.getContentType()==null || !MediaType.APPLICATION_JSON.isCompatibleWith(
                        MediaType.parseMediaType(request.getContentType())))
                    throw problem(415,"UNSUPPORTED_MEDIA_TYPE","Unsupported media type");
                var body=read(request,1024*1024);
                if (!secrets.canVerifyWebhook()) throw problem(503,"SERVICE_UNAVAILABLE","GitHub webhook unavailable");
                var headers=request.getHeaders("X-Hub-Signature-256");
                String signature=headers.hasMoreElements()?headers.nextElement():null;
                if (headers.hasMoreElements() || !secrets.validSignature(body,signature))
                    throw problem(401,"INVALID_SIGNATURE","Invalid GitHub webhook signature");
                request.setAttribute(BODY,body);
            } catch (CoreException e) {
                problems.write(request,response,e.status(),e.code(),e.getMessage());
                return;
            } catch (IllegalArgumentException e) {
                problems.write(request,response,415,"UNSUPPORTED_MEDIA_TYPE","Unsupported media type");
                return;
            }
            chain.doFilter(request,response);
        }
    }
}
