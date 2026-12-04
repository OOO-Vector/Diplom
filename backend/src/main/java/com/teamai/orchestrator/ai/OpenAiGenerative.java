package com.teamai.orchestrator.ai;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Condition;
import org.springframework.context.annotation.ConditionContext;
import org.springframework.context.annotation.Conditional;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.core.type.AnnotatedTypeMetadata;

import java.time.Duration;

@Configuration(proxyBeanMethods=false)
@ConditionalOnProperty(prefix="teamai.llm",name="enabled",havingValue="true")
@Conditional(OpenAiGenerative.Credentials.class)
class OpenAiGenerative {
    @Bean OpenAiResponses openAiResponses(Environment env,AiSpendGuard spend) {
        return new OpenAiResponses(OpenAiResponses.ENDPOINT,env.getRequiredProperty("OPENAI_API_KEY"),
                env.getProperty("teamai.llm.model","gpt-6-luna"),env.getProperty("teamai.llm.reasoning-effort",""),spend);
    }

    @Bean
    @ConditionalOnProperty(prefix="teamai.llm",name="decomposition-enabled",havingValue="true")
    AiProviders.DecompositionProvider decompositionProvider(OpenAiResponses client,Environment env) {
        var limits=limits(env,"decomposition",830_000,20_000,80_000);
        var template=OpenAiResponses.Template.load("decomposition_v1");
        return (spec,budget,usage)->GenerativeDecomposition.generate(client,template,limits,spec,budget,usage);
    }

    @Bean
    @ConditionalOnProperty(prefix="teamai.llm",name="assistant-enabled",havingValue="true")
    AiProviders.AssistantProvider assistantProvider(OpenAiResponses client,Environment env) {
        var limits=limits(env,"assistant",48_000,2_000,20_000);
        var templates=new java.util.EnumMap<AssistantScenario, OpenAiResponses.Template>(AssistantScenario.class);
        for (var scenario : AssistantScenario.values()) {
            templates.put(scenario, OpenAiResponses.Template.load(scenario.template(),"assistant_policy_v2","assistant_v1"));
        }
        return (question,budget,usage)->GenerativeMemory.answer(
                client,templates.get(AssistantScenario.select(question.text())),limits,question,budget,usage);
    }

    @Bean
    @ConditionalOnProperty(prefix="teamai.llm",name="explanation-enabled",havingValue="true")
    AiProviders.ConflictExplanationProvider explanationProvider(OpenAiResponses client,Environment env) {
        var limits=limits(env,"explanation",330_000,1_500,9_000);
        var template=OpenAiResponses.Template.load("conflict_explanation_v1");
        return (evidence,budget,usage)->GenerativeMemory.explain(client,template,limits,evidence,budget,usage);
    }

    private static OpenAiResponses.Limits limits(Environment env,String purpose,int bytes,int tokens,int millis) {
        String prefix="teamai.llm."+purpose+".";
        return new OpenAiResponses.Limits(env.getProperty(prefix+"input-bytes",Integer.class,bytes),
                env.getProperty(prefix+"output-tokens",Integer.class,tokens),
                Duration.ofMillis(env.getProperty(prefix+"timeout-ms",Integer.class,millis)));
    }

    static final class Credentials implements Condition {
        @Override public boolean matches(ConditionContext context,AnnotatedTypeMetadata metadata) {
            return !context.getEnvironment().getProperty("OPENAI_API_KEY","").isBlank();
        }
    }
}
