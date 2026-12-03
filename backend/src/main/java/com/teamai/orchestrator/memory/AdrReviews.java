package com.teamai.orchestrator.memory;

import com.teamai.orchestrator.ai.AiProviders;
import com.teamai.orchestrator.core.api.PageResponse;
import com.teamai.orchestrator.core.application.CoreException;
import com.teamai.orchestrator.core.application.ProjectAccess;
import com.teamai.orchestrator.core.application.ProjectService;
import com.teamai.orchestrator.operations.OperationHandler.Conflict;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static com.teamai.orchestrator.memory.KnowledgeStore.time;
import static com.teamai.orchestrator.memory.KnowledgeStore.uuid;

@Service
class AdrReviews {
    private final JdbcTemplate db;
    private final ProjectAccess access;
    private final MemoryAccess member;
    private final MemoryCommands commands;
    private final Decisions decisions;
    private final ConflictRecords conflicts;
    private final Optional<AiProviders.ConflictInferenceProvider> inference;

    AdrReviews(JdbcTemplate db,ProjectAccess access,MemoryAccess member,MemoryCommands commands,Decisions decisions,
               ConflictRecords conflicts,Optional<AiProviders.ConflictInferenceProvider> inference) {
        this.db=db;
        this.access=access;
        this.member=member;
        this.commands=commands;
        this.decisions=decisions;
        this.conflicts=conflicts;
        this.inference=inference;
    }

    record Input(String outcome,String reason,UUID conflictCheckId,boolean acknowledgeInsufficientContext,String overrideJustification) {}
    record Snapshot(Decisions.Version body,int revision) {}
    record Result(JsonNode body,int revision) {}
    record Review(UUID id,UUID versionId,UUID reviewerId,String outcome,Instant createdAt,String reason,
                  UUID conflictCheckId,String overrideJustification,boolean acknowledgedInsufficientContext) {}

    @Transactional
    public Result review(UUID project,Conflict proposal,String match,String key,Input action) {
        UUID actor=member.check(project,true);
        access.owner(project,actor);
        int expected=MemoryCommands.revision(match);
        var command=commands.key(project,actor,"review_decision",proposal.decisionId(),key,List.of(proposal.versionId(),expected,action));
        var existing=commands.replay(command);
        if (existing.isPresent()) return fromSnapshot(existing.get().body());

        conflicts.statement(project,proposal);
        if ("approve".equals(action.outcome) && action.conflictCheckId!=null) {
            var provider=inference.orElseThrow(()->new CoreException(503,"SERVICE_UNAVAILABLE","Compatible inference model is unavailable"));
            var active=conflicts.activeModel(provider.model()).orElseThrow(()->MemoryAccess.conflict("STALE_CONFLICT_CHECK"));
            Boolean modelMatches=db.queryForObject("""
                    SELECT EXISTS(SELECT 1 FROM conflict_checks WHERE project_id=? AND proposed_decision_id=?
                        AND proposed_version_id=? AND id=? AND model_id=?)
                    """,Boolean.class,project,proposal.decisionId(),proposal.versionId(),action.conflictCheckId,active.id());
            if (!Boolean.TRUE.equals(modelMatches)) {
                boolean known=db.queryForObject("""
                        SELECT EXISTS(SELECT 1 FROM conflict_checks WHERE project_id=? AND proposed_decision_id=?
                            AND proposed_version_id=? AND id=?)
                        """,Boolean.class,project,proposal.decisionId(),proposal.versionId(),action.conflictCheckId);
                if (!known) throw MemoryAccess.missing();
                throw MemoryAccess.conflict("STALE_CONFLICT_CHECK");
            }
        }

        UUID review=UUID.randomUUID();
        String outcome=db.queryForObject("SELECT apply_managed_adr_review(?,?,?,?,?,?,?,?,?,?,?)",String.class,
                project,proposal.decisionId(),proposal.versionId(),actor,expected,review,action.outcome,
                action.conflictCheckId,action.reason,action.overrideJustification,action.acknowledgeInsufficientContext);
        if (!"APPLIED".equals(outcome)) throw problem(outcome);
        var version=decisions.getVersion(project,proposal.decisionId(),proposal.versionId());
        var path="/api/v1/projects/"+project+"/decisions/"+proposal.decisionId()+"/versions/"+proposal.versionId()+"/reviews";
        return fromSnapshot(commands.remember(command,new Snapshot(version,expected+1),path,proposal.versionId()).body());
    }

    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
    public PageResponse<Review> list(UUID project,Conflict proposal,int page,int size) {
        member.check(project,false);
        conflicts.statement(project,proposal);
        long offset=ProjectService.page(page,size).getOffset();
        String where=" WHERE project_id=? AND decision_id=? AND decision_version_id=?";
        long count=db.queryForObject("SELECT count(*) FROM adr_version_reviews"+where,Long.class,project,
                proposal.decisionId(),proposal.versionId());
        var items=db.query("SELECT * FROM adr_version_reviews"+where+" ORDER BY reviewed_at DESC,id DESC LIMIT ? OFFSET ?",
                (r,n)->new Review(uuid(r,"id"),uuid(r,"decision_version_id"),uuid(r,"reviewer_id"),r.getString("outcome"),
                        time(r,"reviewed_at"),r.getString("reason"),uuid(r,"conflict_check_id"),r.getString("override_justification"),
                        r.getBoolean("acknowledged_insufficient_context")),project,proposal.decisionId(),proposal.versionId(),size,offset);
        return PageResponse.of(items,page,size,count);
    }

    private static Result fromSnapshot(JsonNode snapshot) {
        return new Result(snapshot.get("body"),snapshot.get("revision").asInt());
    }

    private static CoreException problem(String code) {
        return switch (code) {
            case "NOT_FOUND" -> MemoryAccess.missing();
            case "FORBIDDEN" -> CoreException.forbidden();
            case "PROJECT_ARCHIVED" -> CoreException.archived();
            case "STALE_REVISION" -> new CoreException(412,code,"Decision revision changed");
            case "OVERRIDE_REQUIRED","ACKNOWLEDGEMENT_REQUIRED","REVIEW_REASON_REQUIRED" ->
                new CoreException(422,code,"Required review information is missing");
            case "VALIDATION_ERROR" -> CoreException.invalid();
            default -> MemoryAccess.conflict(code);
        };
    }
}
