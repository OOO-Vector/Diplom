package com.teamai.orchestrator.ai;

import java.util.regex.Pattern;

/** Routing affects response structure only. It never grants evidence, tools or write access. */
public enum AssistantScenario {
    KNOWLEDGE("assistant_knowledge_v2"),
    GUIDANCE("assistant_guidance_v2"),
    DECISIONS("assistant_decisions_v2");

    private static final int OPTIONS = Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE | Pattern.UNICODE_CHARACTER_CLASS;
    private static final Pattern COMPARE = Pattern.compile(
            "\\b(?:compare|comparison|trade[- ]offs?|versus|vs|explain (?:the |this )?(?:adr|decision)"
            + "|сравни\\p{L}*|сопостав\\p{L}*|разниц\\p{L}*|объясни (?:архитектурное )?решение)\\b", OPTIONS);
    private static final Pattern GUIDE = Pattern.compile(
            "\\b(?:how (?:should|can|to)|recommend\\p{L}*|suggest\\p{L}*"
            + "|как (?:лучше|реализовать|настроить)|рекоменд\\p{L}*|предложи)\\b", OPTIONS);

    private final String template;

    AssistantScenario(String template) { this.template = template; }

    public String template() { return template; }

    public static AssistantScenario select(String question) {
        boolean compare = COMPARE.matcher(question).find();
        boolean guide = GUIDE.matcher(question).find();
        if (compare == guide) return KNOWLEDGE;
        return compare ? DECISIONS : GUIDANCE;
    }
}
