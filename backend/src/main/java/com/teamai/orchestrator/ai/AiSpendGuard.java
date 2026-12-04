package com.teamai.orchestrator.ai;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionException;
import org.springframework.transaction.support.TransactionTemplate;

import static com.teamai.orchestrator.ai.AiProviders.Reason.RATE_LIMITED;
import static com.teamai.orchestrator.ai.AiProviders.Reason.UNAVAILABLE;

/** Reserves a conservative estimate before each billable request. Unknown outcomes keep their reservation. */
@Component
class AiSpendGuard {
    private static final long MAX_SETTING = 1_000_000_000_000L;
    private static final long TOKENS_PER_MILLION = 1_000_000L;
    private final JdbcClient sql;
    private final TransactionTemplate independent;
    private final boolean required;
    private final long limit;
    private final long embeddingRate;
    private final long inputRate;
    private final long outputRate;

    AiSpendGuard(JdbcClient sql, PlatformTransactionManager transactions,
                 @Value("${teamai.ai.spend.required:false}") boolean required,
                 @Value("${teamai.ai.spend.daily-microusd:0}") long limit,
                 @Value("${teamai.ai.spend.embedding-microusd-per-million:0}") long embeddingRate,
                 @Value("${teamai.ai.spend.input-microusd-per-million:0}") long inputRate,
                 @Value("${teamai.ai.spend.output-microusd-per-million:0}") long outputRate) {
        this.sql = sql;
        this.independent = new TransactionTemplate(transactions);
        independent.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        independent.setTimeout(3);
        this.required = required;
        this.limit = limit;
        this.embeddingRate = embeddingRate;
        this.inputRate = inputRate;
        this.outputRate = outputRate;
        if (limit < 0 || limit > MAX_SETTING || limit > 0 && (!valid(embeddingRate) || !valid(inputRate) || !valid(outputRate)))
            throw new IllegalArgumentException("Invalid AI spending limit or token rates");
    }

    private static boolean valid(long rate) {
        return rate > 0 && rate <= MAX_SETTING;
    }

    void embedding(long inputEstimate) throws AiProviders.Failure {
        reserve(inputEstimate * embeddingRate);
    }

    void generation(long inputEstimate, int outputMaximum) throws AiProviders.Failure {
        reserve(inputEstimate * inputRate + outputMaximum * outputRate);
    }

    private void reserve(long scaledEstimate) throws AiProviders.Failure {
        if (limit == 0) {
            if (required) throw new AiProviders.Failure(RATE_LIMITED);
            return;
        }
        long amount = (scaledEstimate + TOKENS_PER_MILLION - 1) / TOKENS_PER_MILLION;
        if (amount > limit) throw new AiProviders.Failure(RATE_LIMITED);
        boolean admitted;
        try {
            admitted = Boolean.TRUE.equals(independent.execute(status -> sql.sql("""
                    INSERT INTO ai_daily_spend (utc_day, reserved_microusd)
                    VALUES ((statement_timestamp() AT TIME ZONE 'UTC')::date, :amount)
                    ON CONFLICT (utc_day) DO UPDATE
                    SET reserved_microusd = ai_daily_spend.reserved_microusd + EXCLUDED.reserved_microusd
                    WHERE ai_daily_spend.reserved_microusd <= :remaining
                    RETURNING reserved_microusd
                    """).param("amount", amount).param("remaining", limit - amount)
                    .query(Long.class).optional().isPresent()));
        } catch (DataAccessException | TransactionException ex) {
            throw new AiProviders.Failure(UNAVAILABLE);
        }
        if (!admitted) throw new AiProviders.Failure(RATE_LIMITED);
    }
}
