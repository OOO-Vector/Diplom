package com.teamai.orchestrator.ai;

/** Reviewed deployment identity. A registry row and the private service must match it exactly. */
public final class FrozenModel {
    public static final AiProviders.ModelIdentity IDENTITY=new AiProviders.ModelIdentity(
            "Semantic Interaction MLP","2cf3734af56d1ce76156","mlp",
            "ccb67bb7ed841df77e7021059a349fbb8fe373fca2f1c70b3ae403eaee7be59d",
            "semantic-interaction-301-v1",AiProviders.EMBEDDING_MODEL,AiProviders.EMBEDDING_DIMENSIONS,
            "94b0c1ae6b4d3105c496b8911156b5193ba39b367f3e20d85cd84059ce68a16a");
    public static final String NLI_REVISION="fa2804872c3b4bd748f38c0185cc85775361e735";
    public static final double THRESHOLD=0.36858537793159485;

    private FrozenModel() {}
}
