package com.teamai.orchestrator.ai;

import java.util.Map;

import static com.teamai.orchestrator.ai.GenerativePayload.*;

final class GenerativeMemory {
    private GenerativeMemory() {}

    static AiProviders.Result<AiProviders.Answer> answer(OpenAiResponses client,OpenAiResponses.Template template,
            OpenAiResponses.Limits limits,AiProviders.Question question,AiProviders.Budget budget,AiProviders.TokenUsage usage)
            throws AiProviders.Failure {
        var result=client.generate(template,limits,Map.of("question",question.text(),"history",question.history(),
                "passages",question.passages()),budget,usage);
        var node=result.payload();
        exact(node,"text","insufficientContext","evidenceIds");
        var flag=node.get("insufficientContext");
        if (!flag.isBoolean()) throw invalid();
        var evidence=citations(node.get("evidenceIds"),question.passages());
        if (flag.asBoolean()!=evidence.isEmpty()) throw invalid();
        return result.as(new AiProviders.Answer(text(node.get("text"),16000),flag.asBoolean(),evidence));
    }

    static AiProviders.Result<AiProviders.Explanation> explain(OpenAiResponses client,OpenAiResponses.Template template,
            OpenAiResponses.Limits limits,AiProviders.ConflictEvidence evidence,AiProviders.Budget budget,AiProviders.TokenUsage usage)
            throws AiProviders.Failure {
        var result=client.generate(template,limits,Map.of("proposedDecision",evidence.proposedDecision(),
                "aggregateOutcome",evidence.outcome(),"compared",evidence.comparisons()),budget,usage);
        var node=result.payload();
        exact(node,"text","evidenceIds");
        var ids=citations(node.get("evidenceIds"),evidence.evidence());
        // The public result already persists the citation set for all evaluated pairs.
        if (ids.isEmpty() || ids.size()!=evidence.comparisons().size()) throw invalid();
        return result.as(new AiProviders.Explanation(text(node.get("text"),12000),ids));
    }
}
