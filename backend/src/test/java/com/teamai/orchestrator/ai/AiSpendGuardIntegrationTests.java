package com.teamai.orchestrator.ai;

import com.teamai.orchestrator.PostgresTestSupport;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.ObjectMapper;

import java.net.URI;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest
class AiSpendGuardIntegrationTests extends PostgresTestSupport {
    @Autowired JdbcClient sql;
    @Autowired PlatformTransactionManager transactions;

    @Test
    void enforcesOnePersistentAtomicLedgerAcrossProviderCallsAndProcessInstances() throws Exception {
        var first = guard(10);
        var second = guard(10);
        var start = new CountDownLatch(1);
        try (var workers = Executors.newFixedThreadPool(8)) {
            var requests = new ArrayList<Future<Boolean>>();
            for (int i = 0; i < 16; i++) {
                boolean embedding = i % 2 == 0;
                requests.add(workers.submit(() -> {
                    start.await(5, TimeUnit.SECONDS);
                    try {
                        if (embedding) first.embedding(2);
                        else second.generation(1, 1);
                        return true;
                    } catch (AiProviders.Failure failure) {
                        assertEquals(AiProviders.Reason.RATE_LIMITED, failure.reason());
                        return false;
                    }
                }));
            }
            start.countDown();
            int admitted = 0;
            for (var result : requests) if (result.get(10, TimeUnit.SECONDS)) admitted++;
            assertEquals(5, admitted);
        }
        assertEquals(10L, sql.sql("select reserved_microusd from ai_daily_spend").query(Long.class).single());
        assertEquals(AiProviders.Reason.RATE_LIMITED,
                assertThrows(AiProviders.Failure.class, () -> guard(10).embedding(1)).reason());
    }

    @Test
    void keepsReservationsAfterCallerRollbackAndRejectsBothAdaptersBeforeHttp() {
        new TransactionTemplate(transactions).executeWithoutResult(status -> {
            assertDoesNotThrow(() -> guard(2).generation(1, 1));
            status.setRollbackOnly();
        });
        var endpoint = URI.create("http://127.0.0.1:1");
        AiProviders.Budget deadline = () -> Duration.ofSeconds(1);
        var embeddings = new OpenAiEmbeddings(new ObjectMapper(), "fixture", endpoint, guard(2));
        var responses = new OpenAiResponses(endpoint, "fixture", "gpt-6-luna", "", guard(2));
        assertEquals(AiProviders.Reason.RATE_LIMITED,
                assertThrows(AiProviders.Failure.class, () -> embeddings.embedBatch(List.of("fixture"), deadline)).reason());
        assertEquals(AiProviders.Reason.RATE_LIMITED, assertThrows(AiProviders.Failure.class,
                () -> responses.generate(OpenAiResponses.Template.load("decomposition_v1"),
                        new OpenAiResponses.Limits(900_000, 128, Duration.ofSeconds(1)),
                        "fixture", deadline, AiProviders.TokenUsage.IGNORE)).reason());
        assertEquals(2L, sql.sql("select reserved_microusd from ai_daily_spend").query(Long.class).single());
    }

    @Test
    void productionWithoutBudgetFailsClosed() {
        assertEquals(AiProviders.Reason.RATE_LIMITED,
                assertThrows(AiProviders.Failure.class, () -> guard(0).embedding(1)).reason());
        assertThrows(IllegalArgumentException.class, () -> new AiSpendGuard(sql, transactions, true, 10, 0, 1, 1));
    }

    private AiSpendGuard guard(long limit) {
        return new AiSpendGuard(sql, transactions, true, limit, 1_000_000, 1_000_000, 1_000_000);
    }
}
