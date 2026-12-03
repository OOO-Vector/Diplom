package com.teamai.orchestrator.memory;

import com.teamai.orchestrator.ai.AiProviders;
import com.teamai.orchestrator.core.application.CoreException;
import com.teamai.orchestrator.operations.OperationHandler;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Component
class ChatAnswerHandler implements OperationHandler {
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
        var question=chats.question(work.project(),work.actor(),((Chat)work.input()).questionId());
        if (!chats.currentScope(work.project(),question.sourceIds())) throw new ClassifiedFailure(FailureCode.SOURCE_SCOPE_INVALID);
        AiProviders.Budget budget=work.deadline()::remaining;
        AiProviders.TokenUsage usage=work.usage()::add;
        try {
            var provider=assistant.orElseThrow(()->new ClassifiedFailure(FailureCode.PROVIDER_UNAVAILABLE));
            var evidence=context.retrieve(new ContextEngine.ContextQuery(work.project(),work.actor(),ContextEngine.Purpose.ASSISTANT,
                    question.sourceIds(),tokens.retrievalQuery(question.text()),ContextEngine.RetrievalBudget.defaults()),
                    budget,usage);
            budget.check();
            if (evidence.evidenceStatus()!=ContextEngine.EvidenceStatus.AVAILABLE || evidence.missingVersions()>0) {
                return new Result(()->chats.answer(work.project(),question,work.id(),INSUFFICIENT,"insufficient_context",List.of()),null,null,null,null);
            }
            var input=new AiProviders.Question(question.text(),chats.history(work.project(),question),
                    WorkflowEvidence.input(evidence.passages()),evidence.evidenceStatus().name(),evidence.missingVersions());
            var result=provider.answer(input,budget);
            usage.record(result);
            budget.check();
            if (result==null || result.value()==null) throw WorkflowEvidence.invalid();
            var answer=result.value();
            MemoryRequests.validateText(answer.text(),16000);
            var citations=WorkflowEvidence.selected(answer.evidenceIds(),evidence.passages());
            if (!answer.insufficientContext() && citations.isEmpty()) throw WorkflowEvidence.invalid();
            return new Result(()->chats.answer(work.project(),question,work.id(),answer.insufficientContext()?INSUFFICIENT:answer.text(),
                    answer.insufficientContext()?"insufficient_context":"grounded",answer.insufficientContext()?List.of():citations),
                    null,null,result.provider(),result.model());
        } catch (ContextEngine.RetrievalFailure e) {
            throw new ClassifiedFailure(WorkflowEvidence.code(e.reason()));
        } catch (AiProviders.Failure e) {
            throw new ClassifiedFailure(WorkflowEvidence.code(e.reason()));
        } catch (CoreException | IllegalArgumentException e) {
            throw WorkflowEvidence.invalid();
        }
    }
}
