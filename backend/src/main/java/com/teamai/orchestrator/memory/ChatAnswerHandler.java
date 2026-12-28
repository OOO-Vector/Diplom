package com.teamai.orchestrator.memory;

import com.teamai.orchestrator.ai.AiProviders;
import com.teamai.orchestrator.ai.AssistantScenario;
import com.teamai.orchestrator.core.application.CoreException;
import com.teamai.orchestrator.operations.OperationHandler;
import org.springframework.stereotype.Component;

import org.slf4j.LoggerFactory;
import tools.jackson.databind.json.JsonMapper;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

@Component
class ChatAnswerHandler implements OperationHandler {
    private static final org.slf4j.Logger LOG=LoggerFactory.getLogger(ChatAnswerHandler.class);
    private static final JsonMapper JSON=JsonMapper.builder().build();
    private static final String INSUFFICIENT="There is insufficient verified project context to answer this question.";
    private final ChatRecords chats;
    private final ContextEngine context;
    private final KnowledgeTokens tokens;
    private final Optional<AiProviders.AssistantProvider> assistant;
    private final Optional<AiProviders.EmbeddingProvider> embeddings;

    ChatAnswerHandler(ChatRecords chats,ContextEngine context,KnowledgeTokens tokens,
                      Optional<AiProviders.AssistantProvider> assistant,Optional<AiProviders.EmbeddingProvider> embeddings) {
        this.chats=chats;
        this.context=context;
        this.tokens=tokens;
        this.assistant=assistant;
        this.embeddings=embeddings;
    }

    @Override public Kind kind() { return Kind.context_chat; }

    @Override public boolean available() { return assistant.isPresent() && embeddings.isPresent(); }

    @Override public void validate(UUID project,UUID actor,Input input) {
        var question=chats.question(project,actor,((Chat)input).questionId());
        if (chats.activeAnswer(project,question.session()) || chats.alreadyAnswered(project,question.id()))
            throw MemoryAccess.conflict("INVALID_STATE");
        if (!chats.currentScope(project,question.sourceIds()))
            throw MemoryAccess.conflict("INVALID_STATE");
    }

    @Override public Result execute(Work work) {
        long started=System.nanoTime();
        var attempt=new Attempt();
        var usage=work.usage();
        AiProviders.Budget budget=work.deadline()::remaining;
        try {
            var question=chats.question(work.project(),work.actor(),((Chat)work.input()).questionId());
            if (!chats.currentScope(work.project(),question.sourceIds())) {
                throw new ClassifiedFailure(FailureCode.SOURCE_SCOPE_INVALID);
            }
            var provider=assistant.orElseThrow(()->new ClassifiedFailure(FailureCode.PROVIDER_UNAVAILABLE));
            long retrievalStarted=System.nanoTime();
            ContextEngine.ContextPackage evidence;
            try {
                evidence=context.retrieve(new ContextEngine.ContextQuery(work.project(),work.actor(),ContextEngine.Purpose.ASSISTANT,
                        question.sourceIds(),tokens.retrievalQuery(question.text()),ContextEngine.RetrievalBudget.defaults()),
                        budget,usage);
            } finally {
                attempt.retrievalMs=elapsed(retrievalStarted);
            }
            attempt.retrieved=evidence.passages().size();
            budget.check();
            if (evidence.evidenceStatus()!=ContextEngine.EvidenceStatus.AVAILABLE || evidence.missingVersions()>0) {
                attempt.outcome="insufficient_context";
                return new Result(()->chats.answer(work.project(),question,work.id(),INSUFFICIENT,"insufficient_context",List.of()),null,null,null,null);
            }
            var input=new AiProviders.Question(question.text(),chats.history(work.project(),question),
                    WorkflowEvidence.input(evidence.passages()),evidence.evidenceStatus().name(),evidence.missingVersions());
            attempt.template=AssistantScenario.select(question.text()).template();
            long modelStarted=System.nanoTime();
            AiProviders.Result<AiProviders.Answer> result;
            try {
                result=provider.answer(input,budget,usage);
            } finally {
                attempt.modelMs=elapsed(modelStarted);
            }
            budget.check();
            if (result==null || result.value()==null) throw WorkflowEvidence.invalid();
            attempt.provider=result.provider();
            attempt.model=result.model();
            var answer=result.value();
            MemoryRequests.validateText(answer.text(),16000);
            var citations=WorkflowEvidence.selected(answer.evidenceIds(),evidence.passages());
            if (answer.insufficientContext()!=citations.isEmpty()) throw WorkflowEvidence.invalid();
            String outcome=answer.insufficientContext()?"insufficient_context":"grounded";
            var computed=new Result(()->chats.answer(work.project(),question,work.id(),answer.insufficientContext()?INSUFFICIENT:answer.text(),
                    outcome,citations),null,null,result.provider(),result.model());
            attempt.outcome=outcome;
            return computed;
        } catch (ContextEngine.RetrievalFailure e) {
            throw attempt.failure(new ClassifiedFailure(WorkflowEvidence.code(e.reason())));
        } catch (AiProviders.Failure e) {
            throw attempt.failure(new ClassifiedFailure(WorkflowEvidence.code(e.reason())));
        } catch (CoreException | IllegalArgumentException e) {
            throw attempt.failure(WorkflowEvidence.invalid());
        } catch (ClassifiedFailure e) {
            throw attempt.failure(e);
        } finally {
            attempt.log(work,elapsed(started));
        }
    }

    private static long elapsed(long since) {
        return TimeUnit.NANOSECONDS.toMillis(System.nanoTime()-since);
    }

    private static final class Attempt {
        String template;
        Integer retrieved;
        Long retrievalMs;
        Long modelMs;
        String provider;
        String model;
        String outcome="failed";
        String errorCode="INTERNAL_ERROR";

        ClassifiedFailure failure(ClassifiedFailure failure) {
            errorCode=failure.code().name();
            return failure;
        }

        void log(Work work,long durationMs) {
            var counts=work.usage().snapshot();
            var event=new LinkedHashMap<String,Object>();
            event.put("event","assistant_attempt");
            event.put("operationId",work.id());
            event.put("correlationId",work.id());
            event.put("operationType",Kind.context_chat.name());
            event.put("attempt",work.attempt());
            event.put("promptTemplate",template);
            event.put("provider",counts.provider()==null?provider:counts.provider());
            event.put("model",counts.model()==null?model:counts.model());
            event.put("durationMs",durationMs);
            event.put("retrievalMs",retrievalMs);
            event.put("modelMs",modelMs);
            event.put("retrievalResultCount",retrieved);
            event.put("outcome",outcome);
            event.put("inputTokens",counts.input());
            event.put("outputTokens",counts.output());
            event.put("errorCode",outcome.equals("failed")?errorCode:null);
            LOG.info(JSON.writeValueAsString(event));
        }
    }
}
