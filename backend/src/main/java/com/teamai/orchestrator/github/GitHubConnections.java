package com.teamai.orchestrator.github;

import com.teamai.orchestrator.core.application.CoreException;
import com.teamai.orchestrator.infrastructure.security.ApiProblems;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.security.MessageDigest;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.UUID;

import static com.teamai.orchestrator.github.GitHubScope.*;

@Service
class GitHubConnections {
    private final JdbcTemplate db;
    private final TransactionTemplate tx;
    private final GitHubScope scope;
    private final GitHubClient client;
    private final GitHubSecrets secrets;
    private final ObjectMapper json;
    private final ApiProblems problems;

    GitHubConnections(JdbcTemplate db,PlatformTransactionManager manager,GitHubScope scope,
                      GitHubClient client,GitHubSecrets secrets,ObjectMapper json,ApiProblems problems) {
        this.db=db;
        tx=new TransactionTemplate(manager);
        this.scope=scope;
        this.client=client;
        this.secrets=secrets;
        this.json=json;
        this.problems=problems;
    }

    record Authorization(String authorizationUrl,Instant expiresAt) {}
    record View(UUID id,String repositoryId,String repositoryOwner,String repositoryName,String status,
                int revision,Instant verifiedAt,Instant updatedAt) {}
    record Connection(View view,long installation) {
        GitHubClient.Repository repository() {
            return new GitHubClient.Repository(Long.parseLong(view.repositoryId),installation,view.repositoryOwner,view.repositoryName);
        }
        boolean verifiedActive() { return view.status.equals("active") && view.verifiedAt!=null; }
    }
    record Outcome(int status,JsonNode body) {}
    private record Claim(long installation,long repository,String verifier,Outcome replay) {}
    private record Replay(byte[] digest,JsonNode body,Integer status,boolean running) {}

    @Transactional(readOnly=true)
    public View read(UUID project) {
        scope.check(project,scope.actor(),false,false);
        var current=current(project);
        if (current==null) throw missing();
        return current.view;
    }

    @Transactional
    public Authorization begin(UUID project,String intent,long installation,long repository,String match) {
        UUID actor=scope.actor();
        scope.check(project,actor,true,true);
        Integer revision=preconditions(current(project),intent,match);
        if (!client.available() || !secrets.canAuthorize()) throw unavailable();
        db.execute("SELECT pg_advisory_xact_lock(480142302)");
        cleanup();
        long outstanding=db.queryForObject("""
                SELECT count(*) FROM github_authorization_attempts WHERE claimed_at IS NULL
                    AND expires_at>clock_timestamp() AND project_id=?
                """,Long.class,project);
        if (outstanding>=5 || db.queryForObject("""
                SELECT count(*) FROM github_authorization_attempts WHERE claimed_at IS NULL
                    AND expires_at>clock_timestamp()
                """,Long.class)>=1000) throw limited();

        String state=GitHubSecrets.randomToken(), verifier=GitHubSecrets.randomToken();
        byte[] digest=GitHubSecrets.digest(state);
        Instant expires=db.queryForObject("""
                INSERT INTO github_authorization_attempts(state_digest,project_id,actor_id,installation_id,repository_id,
                    intent,expected_revision,verifier_ciphertext,expires_at)
                VALUES (?,?,?,?,?,?,?,?,clock_timestamp()+interval '5 minutes') RETURNING expires_at
                """,(r,n)->instant(r,"expires_at"),digest,project,actor,installation,repository,intent,revision,
                secrets.protect(verifier,digest));
        return new Authorization(client.authorizationUrl(state,GitHubClient.encode(GitHubSecrets.digest(verifier))),expires);
    }

    Outcome complete(UUID project,String intent,String match,String key,String code,String state) {
        UUID actor=scope.actor();
        key(key);
        if (!state.matches("[A-Za-z0-9_-]{43}") || code.isBlank() || code.length()>512
                || code.codePoints().anyMatch(Character::isISOControl)) throw invalidAuthorization();
        byte[] stateDigest=GitHubSecrets.digest(state);
        byte[] requestDigest=GitHubSecrets.digest(json.writeValueAsBytes(new String[]{intent,match,state,code}));
        var claim=tx.execute(status -> claim(project,actor,intent,match,key,stateDigest,requestDigest));
        if (claim.replay!=null) return claim.replay;

        try {
            var verified=client.verify(code,claim.verifier,claim.installation,claim.repository);
            return tx.execute(status -> {
                if (!scope.actor().equals(actor)) throw invalidAuthorization();
                scope.check(project,actor,true,true);
                var current=current(project);
                preconditions(current,intent,match);
                if (current!=null && (current.installation!=verified.installation()
                        || !current.view.repositoryId.equals(Long.toString(verified.id())))) checkPublication(project,false);
                var view=activate(project,actor,current,verified);
                return remember(stateDigest,new Outcome(intent.equals("connect")?201:200,json.valueToTree(view)));
            });
        } catch (GitHubClient.Failure e) {
            var failure=switch(e.reason) {
                case AUTHORIZATION, REJECTED -> invalidAuthorization();
                case FORBIDDEN, NOT_FOUND -> problem(403,"GITHUB_REPOSITORY_FORBIDDEN","GitHub repository authority not verified");
                default -> unavailable();
            };
            return recordFailure(stateDigest,failure);
        } catch (CoreException e) {
            return recordFailure(stateDigest,e);
        }
    }

    private Claim claim(UUID project,UUID actor,String intent,String match,String key,byte[] stateDigest,byte[] requestDigest) {
        scope.check(project,actor,true,true);
        var stored=db.query("""
                SELECT request_digest,response_snapshot,response_status,claimed_at+interval '40 seconds'>clock_timestamp() running
                FROM github_authorization_attempts WHERE project_id=? AND actor_id=? AND intent=? AND idempotency_key=?
                """,(r,n)->new Replay(r.getBytes(1),tree(r.getString(2)),r.getObject(3,Integer.class),r.getBoolean(4)),
                project,actor,intent,key).stream().findFirst();
        if (stored.isPresent()) {
            var replay=stored.get();
            if (!MessageDigest.isEqual(replay.digest,requestDigest)) throw conflict("IDEMPOTENCY_CONFLICT");
            if (replay.status!=null) return new Claim(0,0,null,new Outcome(replay.status,replay.body));
            if (replay.running) throw conflict("GITHUB_AUTHORIZATION_IN_PROGRESS");
            throw invalidAuthorization();
        }
        if (!client.available() || !secrets.canAuthorize()) throw unavailable();
        Integer revision=intent.equals("replace")?revision(match):null;
        if (revision==null && match!=null) throw CoreException.invalid();
        var attempt=db.query("""
                SELECT installation_id,repository_id,verifier_ciphertext FROM github_authorization_attempts
                WHERE state_digest=? AND project_id=? AND actor_id=? AND intent=?
                    AND expected_revision IS NOT DISTINCT FROM cast(? AS integer)
                    AND claimed_at IS NULL AND expires_at>clock_timestamp() AND verifier_ciphertext IS NOT NULL FOR UPDATE
                """,(r,n)->new Claim(r.getLong(1),r.getLong(2),secrets.unprotect(r.getBytes(3),stateDigest),null),
                stateDigest,project,actor,intent,revision).stream().findFirst().orElseThrow(GitHubScope::invalidAuthorization);
        preconditions(current(project),intent,match);
        db.update("""
                UPDATE github_authorization_attempts SET claimed_at=clock_timestamp(),verifier_ciphertext=NULL,
                   idempotency_key=?,request_digest=? WHERE state_digest=?
                """,key,requestDigest,stateDigest);
        return attempt;
    }

    private JsonNode tree(String value) { return value==null?null:json.readTree(value); }

    private Outcome recordFailure(byte[] digest,CoreException e) {
        return tx.execute(status -> remember(digest,new Outcome(e.status(),json.valueToTree(problems.body(e.status(),e.code(),e.getMessage())))));
    }

    private Outcome remember(byte[] digest,Outcome outcome) {
        db.update("UPDATE github_authorization_attempts SET response_status=?,response_snapshot=?::jsonb WHERE state_digest=?",
                outcome.status,json.writeValueAsString(outcome.body),digest);
        return outcome;
    }

    @Transactional
    public void disconnect(UUID project,String match) {
        scope.check(project,scope.actor(),true,true);
        var current=current(project);
        if (current==null) throw missing();
        expect(current.view.revision,revision(match));
        if (current.view.status.equals("disconnected")) return;
        checkPublication(project,true);
        db.update("UPDATE github_connections SET status='disconnected',revision=revision+1,updated_at=clock_timestamp() WHERE id=?",current.view.id);
    }

    private void checkPublication(UUID project,boolean disconnect) {
        if (Boolean.TRUE.equals(db.queryForObject("""
                SELECT EXISTS(SELECT 1 FROM github_jobs WHERE project_id=? AND status IN ('queued','running'))
                  OR EXISTS(SELECT 1 FROM github_issues WHERE project_id=? AND creation_state='unknown')
                  OR EXISTS(SELECT 1 FROM github_relationship_effects WHERE project_id=? AND sync_status='unknown')
                """,Boolean.class,project,project,project))) throw conflict("PUBLICATION_IN_FLIGHT");
        if (Boolean.TRUE.equals(db.queryForObject("""
                SELECT EXISTS(SELECT 1 FROM backlogs WHERE project_id=? AND publication_confirmed_at IS NOT NULL AND status<>'published')
                """,Boolean.class,project))) throw conflict(disconnect?"PUBLICATION_IN_FLIGHT":"PUBLICATION_INCOMPLETE");
    }

    private static Integer preconditions(Connection current,String intent,String match) {
        if (intent.equals("connect")) {
            if (match!=null) throw CoreException.invalid();
            if (current!=null && current.view.status.equals("active")) throw conflict("CONNECTION_EXISTS");
            return null;
        }
        int expected=revision(match);
        if (current==null) throw conflict("CONNECTION_MISSING");
        expect(current.view.revision,expected);
        return expected;
    }

    private View activate(UUID project,UUID actor,Connection prior,GitHubClient.Repository repo) {
        int revision=prior==null?1:prior.view.revision+1;
        var id=db.query("""
                SELECT id FROM github_connections WHERE project_id=? AND repository_id=? AND installation_id=?
                ORDER BY revision DESC LIMIT 1
                """,(r,n)->r.getObject(1,UUID.class),project,repo.id(),repo.installation()).stream().findFirst();
        if (prior!=null && id.filter(prior.view.id::equals).isEmpty()) db.update("""
                UPDATE github_connections SET current_connection=false,status='disconnected',updated_at=clock_timestamp() WHERE id=?
                """,prior.view.id);
        if (id.isPresent()) {
            db.update("""
                    UPDATE github_connections SET current_connection=true,status='active',revision=?,connected_by=?,
                       repository_owner=?,repository_name=?,verified_at=clock_timestamp(),updated_at=clock_timestamp() WHERE id=?
                    """,revision,actor,repo.owner(),repo.name(),id.get());
        } else {
            db.update("""
                    INSERT INTO github_connections(id,project_id,connected_by,installation_id,repository_id,repository_owner,
                       repository_name,revision,verified_at) VALUES (?,?,?,?,?,?,?,?,clock_timestamp())
                    """,UUID.randomUUID(),project,actor,repo.installation(),repo.id(),repo.owner(),repo.name(),revision);
        }
        return current(project).view;
    }

    Connection current(UUID project) {
        return db.query("SELECT * FROM github_connections WHERE project_id=? AND current_connection",
                (r,n)->map(r),project).stream().findFirst().orElse(null);
    }

    Connection byId(UUID project,UUID id) {
        return db.query("SELECT * FROM github_connections WHERE project_id=? AND id=?",
                (r,n)->map(r),project,id).stream().findFirst().orElseThrow(GitHubScope::missing);
    }

    private static Connection map(ResultSet r) throws SQLException {
        return new Connection(new View(r.getObject("id",UUID.class),Long.toString(r.getLong("repository_id")),
                r.getString("repository_owner"),r.getString("repository_name"),r.getString("status"),
                r.getInt("revision"),instant(r,"verified_at"),instant(r,"updated_at")),r.getLong("installation_id"));
    }

    static Instant instant(ResultSet r,String name) throws SQLException {
        var stamp=r.getTimestamp(name);
        return stamp==null?null:stamp.toInstant();
    }

    @Scheduled(fixedDelay=60000)
    public void cleanup() {
        db.update("""
                DELETE FROM github_authorization_attempts WHERE state_digest IN (
                   SELECT state_digest FROM github_authorization_attempts WHERE
                      (claimed_at IS NULL AND expires_at<=clock_timestamp())
                      OR (claimed_at<clock_timestamp()-interval '24 hours')
                   ORDER BY expires_at LIMIT 512 FOR UPDATE SKIP LOCKED)
                """);
    }
}
