package com.teamai.orchestrator.ai;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.SimpleTransactionStatus;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class AiSpendGuardTests {
    private final JdbcClient sql = mock(JdbcClient.class);
    private final PlatformTransactionManager transactions = mock(PlatformTransactionManager.class);
    private final SimpleTransactionStatus status = new SimpleTransactionStatus();
    private final JdbcClient.StatementSpec statement = mock(JdbcClient.StatementSpec.class);
    private final JdbcClient.MappedQuerySpec<Long> result = mock();

    @BeforeEach
    void connectLedger() {
        when(transactions.getTransaction(any())).thenReturn(status);
        when(sql.sql(anyString())).thenReturn(statement);
        when(statement.param(anyString(), anyLong())).thenReturn(statement);
        when(statement.query(Long.class)).thenReturn(result);
    }

    @Test
    void zeroBudgetOnlyBlocksWhenAProductionLimitIsRequired() {
        assertDoesNotThrow(() -> guard(false, 0).embedding(1));
        assertEquals(AiProviders.Reason.RATE_LIMITED,
                assertThrows(AiProviders.Failure.class, () -> guard(true, 0).embedding(1)).reason());
        verifyNoInteractions(sql, transactions);
    }

    @Test
    void roundsEmbeddingChargeUpAndCommitsBeforeDispatch() throws Exception {
        when(result.optional()).thenReturn(Optional.of(1L));
        guard(true, 10).embedding(1);

        verify(statement).param("amount", 1L);
        verify(statement).param("remaining", 9L);
        verify(transactions).getTransaction(argThat(definition ->
                definition.getPropagationBehavior() == TransactionDefinition.PROPAGATION_REQUIRES_NEW));
        verify(transactions).commit(status);
    }

    @Test
    void reservesInputAndMaximumOutputAtTheirOwnRates() throws Exception {
        when(result.optional()).thenReturn(Optional.of(5L));
        guard(true, 5).generation(3, 1);

        verify(statement).param("amount", 5L);
        verify(statement).param("remaining", 0L);
        verify(transactions).commit(status);
    }

    @Test
    void rejectsCallLargerThanTheWholeDailyBudgetWithoutOpeningATransaction() {
        assertEquals(AiProviders.Reason.RATE_LIMITED,
                assertThrows(AiProviders.Failure.class, () -> guard(true, 4).generation(3, 1)).reason());
        verifyNoInteractions(sql, transactions);
    }

    @Test
    void rejectsWhenTheAtomicReservationFindsNoCapacity() {
        when(result.optional()).thenReturn(Optional.empty());
        assertEquals(AiProviders.Reason.RATE_LIMITED,
                assertThrows(AiProviders.Failure.class, () -> guard(true, 2).embedding(3)).reason());
    }

    @Test
    void failsClosedWhenTheLedgerIsUnavailable() {
        when(result.optional()).thenThrow(new DataAccessResourceFailureException("test outage"));
        assertEquals(AiProviders.Reason.UNAVAILABLE,
                assertThrows(AiProviders.Failure.class, () -> guard(true, 10).generation(3, 1)).reason());
        verify(transactions).rollback(status);
    }

    @Test
    void rejectsInvalidBudgetAndRates() {
        assertThrows(IllegalArgumentException.class, () -> guard(true, -1));
        assertThrows(IllegalArgumentException.class, () -> guard(true, 1_000_000_000_001L));
        assertThrows(IllegalArgumentException.class,
                () -> new AiSpendGuard(sql, transactions, true, 1, 0, 1, 1));
        assertThrows(IllegalArgumentException.class,
                () -> new AiSpendGuard(sql, transactions, true, 1, 1, 1_000_000_000_001L, 1));
        assertThrows(IllegalArgumentException.class,
                () -> new AiSpendGuard(sql, transactions, true, 1, 1, 1, 0));
    }

    private AiSpendGuard guard(boolean required, long limit) {
        return new AiSpendGuard(sql, transactions, required, limit, 500_000, 1_000_000, 2_000_000);
    }
}
