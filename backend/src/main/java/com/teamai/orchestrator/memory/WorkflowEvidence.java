package com.teamai.orchestrator.memory;

import com.teamai.orchestrator.ai.AiProviders;
import com.teamai.orchestrator.operations.OperationHandler.ClassifiedFailure;
import com.teamai.orchestrator.operations.OperationHandler.FailureCode;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.UUID;

final class WorkflowEvidence {
    private WorkflowEvidence() {}

    record Citation(UUID sourceId,UUID sourceVersionId,UUID chunkId,String title,String excerpt,String href) {
        static Citation of(UUID project,UUID source,UUID version,UUID chunk,String title,String excerpt) {
            return new Citation(source,version,chunk,title,excerpt,"/api/v1/projects/"+project
                    +"/knowledge-sources/"+source+"/versions/"+version+"?chunkId="+chunk);
        }
    }

    static List<AiProviders.Passage> input(List<ContextEngine.Passage> passages) {
        return passages.stream().map(p->new AiProviders.Passage(p.chunkId(),p.excerpt(),p.sourceType())).toList();
    }

    static List<ContextEngine.Passage> selected(List<UUID> ids,List<ContextEngine.Passage> supplied) {
        if (ids==null || ids.size()>5) throw invalid();
        var remaining=new HashMap<UUID,ContextEngine.Passage>();
        for (var item : supplied) remaining.put(item.chunkId(),item);
        List<ContextEngine.Passage> selected=new ArrayList<>();
        for (UUID id : ids) {
            var match=remaining.remove(id);
            if (match==null) throw invalid();
            selected.add(match);
        }
        return List.copyOf(selected);
    }

    static FailureCode code(AiProviders.Reason reason) {
        return switch (reason) {
            case UNAVAILABLE -> FailureCode.PROVIDER_UNAVAILABLE;
            case RATE_LIMITED -> FailureCode.PROVIDER_RATE_LIMITED;
            case TIMEOUT -> FailureCode.OPERATION_TIMEOUT;
            case INVALID_RESPONSE -> FailureCode.INVALID_PROVIDER_RESPONSE;
            case REJECTED -> FailureCode.PROVIDER_REJECTED;
        };
    }

    static FailureCode code(ContextEngine.FailureReason reason) {
        return switch (reason) {
            case UNAVAILABLE -> FailureCode.PROVIDER_UNAVAILABLE;
            case TIMEOUT -> FailureCode.OPERATION_TIMEOUT;
            case RATE_LIMITED -> FailureCode.PROVIDER_RATE_LIMITED;
            case INVALID_EMBEDDING -> FailureCode.INVALID_PROVIDER_RESPONSE;
            case PROVIDER_REJECTED -> FailureCode.PROVIDER_REJECTED;
            case INDEX_NOT_READY -> FailureCode.INDEX_NOT_READY;
            case CANDIDATE_BUDGET_EXCEEDED -> FailureCode.PROVIDER_REJECTED;
        };
    }

    static ClassifiedFailure invalid() {
        return new ClassifiedFailure(FailureCode.INVALID_PROVIDER_RESPONSE);
    }
}
