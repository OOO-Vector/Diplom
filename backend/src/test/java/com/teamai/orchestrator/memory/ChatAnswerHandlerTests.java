package com.teamai.orchestrator.memory;

import com.teamai.orchestrator.ai.AiProviders;
import com.teamai.orchestrator.core.application.CoreException;
import com.teamai.orchestrator.operations.OperationHandler.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static com.teamai.orchestrator.memory.ContextEngine.EvidenceStatus.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class ChatAnswerHandlerTests {
    private final UUID project = UUID.randomUUID(), actor = UUID.randomUUID(), source = UUID.randomUUID();
    private final ChatRecords chats = mock(ChatRecords.class);
    private final ContextEngine context = mock(ContextEngine.class);
    private final AiProviders.AssistantProvider assistant = mock(AiProviders.AssistantProvider.class);
    private final ChatAnswerHandler handler = new ChatAnswerHandler(chats, context, new KnowledgeTokens(), Optional.of(assistant),
            Optional.of(mock(AiProviders.EmbeddingProvider.class)));
    private final ChatRecords.Question question = new ChatRecords.Question(UUID.randomUUID(), UUID.randomUUID(), 3,
            "How is room booking approved?", Set.of(source));
    private final Chat input = new Chat(question.id());
    private final Work work = new Work(UUID.randomUUID(), project, actor, input, 2,
            new Deadline(System.nanoTime() + Duration.ofSeconds(15).toNanos()), new Usage());
    private final ContextEngine.Passage passage = new ContextEngine.Passage(source, UUID.randomUUID(), UUID.randomUUID(),
            "Booking requires an approval.", 6, 0.1, "decision");

    @BeforeEach void authorizeQuestion() {
        when(chats.question(project, actor, question.id())).thenReturn(question);
        when(chats.currentScope(project, question.sourceIds())).thenReturn(true);
    }

    @Test void existingAnswerRejectsAnotherEnqueue() {
        when(chats.alreadyAnswered(project, question.id())).thenReturn(true);
        assertThatThrownBy(() -> handler.validate(project, actor, input)).isInstanceOfSatisfying(CoreException.class,
                failure -> assertThat(failure.code()).isEqualTo("INVALID_STATE"));
        verifyNoInteractions(context, assistant);
    }

    @Test void retiredKnowledgeScopeStopsBeforeRetrieval() {
        when(chats.currentScope(project, question.sourceIds())).thenReturn(false);
        fails(FailureCode.SOURCE_SCOPE_INVALID);
        verifyNoInteractions(context, assistant);
    }

    @Test void partialEvidenceProducesExplicitFallbackWithoutAssistantCall() throws Exception {
        evidence(INSUFFICIENT_CONTEXT, 1);
        var id = UUID.randomUUID();
        when(chats.answer(eq(project), same(question), eq(work.id()), contains("insufficient verified project context"),
                eq("insufficient_context"), eq(List.of()))).thenReturn(id);
        var result = handler.execute(work);

        verifyNoInteractions(assistant);
        verify(chats, never()).answer(any(), any(), any(), anyString(), anyString(), anyList());
        assertThat(result.writer().persist()).isEqualTo(id);
    }

    @Test void groundedAnswerUsesOriginalQuestionIdentityAndExactCitations() throws Exception {
        evidence(AVAILABLE, 0);
        var answerId = UUID.randomUUID();
        var history = List.of(new AiProviders.ConversationTurn("user", "Which rooms are available?"));
        when(chats.history(project, question)).thenReturn(history);
        when(assistant.answer(any(), any(), same(work.usage()))).thenAnswer(call -> {
            AiProviders.Question request = call.getArgument(0);
            assertThat(request.text()).isEqualTo(question.text());
            assertThat(request.history()).containsExactlyElementsOf(history);
            assertThat(request.passages()).containsExactly(new AiProviders.Passage(passage.chunkId(), passage.excerpt()));
            return new AiProviders.Result<>(new AiProviders.Answer("Ask the coordinator.", false, List.of(passage.chunkId())),
                    "fixture", "small", 12, 4);
        });
        when(chats.answer(project, question, work.id(), "Ask the coordinator.", "grounded", List.of(passage))).thenReturn(answerId);

        var result = handler.execute(work);
        assertThat(result.provider()).isEqualTo("fixture");
        assertThat(result.model()).isEqualTo("small");
        assertThat(result.writer().persist()).isEqualTo(answerId);
    }

    @Test void fabricatedOrDuplicateCitationsCannotBePersisted() throws Exception {
        evidence(AVAILABLE, 0);
        when(assistant.answer(any(), any(), any())).thenReturn(
                answer(false, List.of(UUID.randomUUID())), answer(false, List.of(passage.chunkId(), passage.chunkId())),
                answer(true, List.of(passage.chunkId())), answer(false, List.of()));
        for (int attempt = 0; attempt < 4; attempt++) fails(FailureCode.INVALID_PROVIDER_RESPONSE);
    }

    @ParameterizedTest
    @CsvSource({"UNAVAILABLE,PROVIDER_UNAVAILABLE", "TIMEOUT,OPERATION_TIMEOUT", "RATE_LIMITED,PROVIDER_RATE_LIMITED",
            "INVALID_RESPONSE,INVALID_PROVIDER_RESPONSE", "REJECTED,PROVIDER_REJECTED"})
    void providerFailuresKeepRetryClassification(AiProviders.Reason reason, FailureCode expected) throws Exception {
        evidence(AVAILABLE, 0);
        when(assistant.answer(any(), any(), any())).thenThrow(new AiProviders.Failure(reason));
        fails(expected);
    }

    @ParameterizedTest
    @CsvSource({"UNAVAILABLE,PROVIDER_UNAVAILABLE", "TIMEOUT,OPERATION_TIMEOUT", "RATE_LIMITED,PROVIDER_RATE_LIMITED",
            "INVALID_EMBEDDING,INVALID_PROVIDER_RESPONSE", "PROVIDER_REJECTED,PROVIDER_REJECTED",
            "INDEX_NOT_READY,INDEX_NOT_READY", "CANDIDATE_BUDGET_EXCEEDED,PROVIDER_REJECTED"})
    void retrievalFailureNeverLooksLikeEmptyEvidence(ContextEngine.FailureReason reason, FailureCode expected) {
        when(context.retrieve(any(), any(), any())).thenThrow(new ContextEngine.RetrievalFailure(reason));
        fails(expected);
        verifyNoInteractions(assistant);
    }

    private void evidence(ContextEngine.EvidenceStatus status, int missing) {
        when(context.retrieve(argThat(query -> query.projectId().equals(project) && query.actor().equals(actor)
                && query.purpose() == ContextEngine.Purpose.ASSISTANT && query.optionalSourceIds().equals(Set.of(source))),
                any(), same(work.usage()))).thenReturn(new ContextEngine.ContextPackage(List.of(passage), status, missing,
                AiProviders.EMBEDDING_MODEL, AiProviders.EMBEDDING_DIMENSIONS));
    }

    private AiProviders.Result<AiProviders.Answer> answer(boolean insufficient, List<UUID> citations) {
        return new AiProviders.Result<>(new AiProviders.Answer("Do not return unsupported claims.", insufficient, citations),
                "fixture", "small", 5, 5);
    }

    private void fails(FailureCode expected) {
        assertThatThrownBy(() -> handler.execute(work)).isInstanceOfSatisfying(ClassifiedFailure.class,
                failure -> assertThat(failure.code()).isEqualTo(expected));
        verify(chats, never()).answer(any(), any(), any(), anyString(), anyString(), anyList());
    }
}
