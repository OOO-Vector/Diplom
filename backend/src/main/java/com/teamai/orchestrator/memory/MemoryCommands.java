package com.teamai.orchestrator.memory;

import com.teamai.orchestrator.core.application.CoreException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Optional;
import java.util.UUID;

@Component
class MemoryCommands {
    private final JdbcTemplate db;
    private final ObjectMapper json;

    MemoryCommands(JdbcTemplate db,ObjectMapper json) { this.db=db; this.json=json; }

    record Key(UUID project,UUID actor,String action,String targetType,UUID target,String key,byte[] digest) {}
    record Response(JsonNode body,String location) {}

    Key key(UUID project,UUID actor,String action,UUID target,String token,Object payload) {
        if (token==null || !token.matches("[A-Za-z0-9._~-]{16,128}")) throw CoreException.invalid();
        return new Key(project,actor,action,("create_decision_version".equals(action) || "review_decision".equals(action))?"decision":"project",target,token,digest(payload));
    }

    byte[] digest(Object payload) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(json.writeValueAsBytes(payload));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable");
        }
    }

    Optional<Response> replay(Key k) {
        return db.query("""
                SELECT request_digest,response_snapshot,response_location FROM job_idempotency WHERE project_id=? AND actor_id=?
                    AND operation_type=? AND target_type=? AND target_id=? AND idempotency_key=?
                """,(r,n)->{
            if (!MessageDigest.isEqual(k.digest,r.getBytes(1))) throw MemoryAccess.conflict("IDEMPOTENCY_CONFLICT");
            return new Response(json.readTree(r.getString(2)),r.getString(3));
        },k.project,k.actor,k.action,k.targetType,k.target,k.key).stream().findFirst();
    }

    Response remember(Key k,Object body,String path,UUID result) {
        JsonNode node=json.valueToTree(body);
        db.update("""
                INSERT INTO job_idempotency(project_id,actor_id,operation_type,target_type,target_id,idempotency_key,
                    request_digest,response_status,response_location,response_ref,expires_at,response_snapshot)
                VALUES (?,?,?,?,?,?,?,?,?,?,now()+interval '24 hours',?::jsonb)
                """,k.project,k.actor,k.action,k.targetType,k.target,k.key,k.digest,k.action.equals("review_decision")?200:201,path,result,json.writeValueAsString(node));
        return new Response(node,path);
    }

    static int revision(String tag) {
        if (tag==null) throw new CoreException(428,"REVISION_REQUIRED","Decision revision required");
        if (!tag.matches("\"[1-9][0-9]{0,9}\"")) throw CoreException.invalid();
        try {
            return Integer.parseInt(tag.substring(1,tag.length()-1));
        } catch (NumberFormatException e) {
            throw CoreException.invalid();
        }
    }
}
