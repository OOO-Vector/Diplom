package com.teamai.orchestrator.memory;

import com.teamai.orchestrator.core.application.CoreException;
import com.teamai.orchestrator.operations.OperationHandler.Indexing;
import com.teamai.orchestrator.operations.Operations;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
public class SystemKnowledgeIndexing {
    private static final Logger LOG=LoggerFactory.getLogger(SystemKnowledgeIndexing.class);
    private static final int MAX_PROJECTS_PER_POLL=16;

    private final KnowledgeStore store;
    private final Operations operations;
    private final IndexKnowledge handler;
    private final boolean workerEnabled;
    private final int projectLimit;

    SystemKnowledgeIndexing(KnowledgeStore store,Operations operations,IndexKnowledge handler,
            @Value("${teamai.operations.worker-enabled:true}") boolean workerEnabled,
            @Value("${teamai.operations.project-limit:8}") int projectLimit) {
        this.store=store;
        this.operations=operations;
        this.handler=handler;
        this.workerEnabled=workerEnabled;
        this.projectLimit=projectLimit;
    }

    @Scheduled(fixedDelayString="${teamai.memory.system-index-poll-ms:5000}")
    void poll() {
        if (!workerEnabled) return;
        try {
            enqueuePending();
        } catch (RuntimeException e) {
            LOG.warn("system_index_poll_failed failure_type={}",e.getClass().getSimpleName());
        }
    }

    public int enqueuePending() {
        if (!handler.available()) return 0;
        int queued=0;
        for (var candidate : store.pendingSystemIndexes(projectLimit,MAX_PROJECTS_PER_POLL)) {
            try {
                if (operations.enqueueSystemIndex(candidate.project(),candidate.owner(),
                        new Indexing(candidate.source(),candidate.version()))) queued++;
            } catch (CoreException e) {
                // Capacity, authorization or current-version eligibility can change after selection.
                if (e.status()!=429 && e.status()!=404 && e.status()!=403 && e.status()!=409) throw e;
            }
        }
        return queued;
    }
}
