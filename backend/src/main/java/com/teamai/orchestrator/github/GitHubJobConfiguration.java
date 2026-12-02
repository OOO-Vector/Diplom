package com.teamai.orchestrator.github;

import com.teamai.orchestrator.operations.OperationHandler;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.UUID;

@Configuration(proxyBeanMethods=false)
class GitHubJobConfiguration {
    @Bean OperationHandler githubPublication(GitHubClient client,ObjectProvider<GitHubEffects> effects) {
        return handler(OperationHandler.Kind.github_publication,client,effects);
    }

    @Bean OperationHandler githubReconciliation(GitHubClient client,ObjectProvider<GitHubEffects> effects) {
        return handler(OperationHandler.Kind.github_reconciliation,client,effects);
    }

    private static OperationHandler handler(OperationHandler.Kind kind,GitHubClient client,ObjectProvider<GitHubEffects> effects) {
        return new OperationHandler() {
            @Override public Kind kind() { return kind; }
            @Override public boolean available() { return client.available(); }
            @Override public void validate(UUID project,UUID actor,Input input) {
                // The GitHub command has already validated and reserved the domain input under its project lock.
            }
            @Override public Result execute(Work work) { return effects.getObject().execute(work); }
        };
    }
}
