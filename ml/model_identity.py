"""Public internal identity of the checked-in EXP-15 runtime bundle."""
MODEL = {
    "modelName": "Semantic Interaction MLP",
    "modelVersion": "2cf3734af56d1ce76156",
    "algorithm": "mlp",
    "artifactSha256": "ccb67bb7ed841df77e7021059a349fbb8fe373fca2f1c70b3ae403eaee7be59d",
    "bundleSha256": "94b0c1ae6b4d3105c496b8911156b5193ba39b367f3e20d85cd84059ce68a16a",
    "featureSchemaVersion": "semantic-interaction-301-v1",
    "embeddingModel": "text-embedding-3-small",
    "embeddingDimensions": 1536,
}
THRESHOLD = 0.36858537793159485
NLI_REPO = "cross-encoder/nli-deberta-v3-small"
NLI_REVISION = "fa2804872c3b4bd748f38c0185cc85775361e735"
NLI_CHECKSUMS = {
    "added_tokens.json": "a4b6bfe668f2b3cf6f0cd535e98a0663d2d0d4a4a15f13075ad3597d33985a23",
    "config.json": "885d0dceae8fa5c136da9209121ec9eb11160488e840de3bc1f29353674e5712",
    "model.safetensors": "ebc79588dd73ccfb6a3f6078519cfbf512c5305384c5ea1845bc71cd32216e86",
    "special_tokens_map.json": "ed7c099c988dbb414b18a6980d20cb57b91b7cd119f6f6941eb364b0e892e712",
    "spm.model": "c679fbf93643d19aab7ee10c0b99e460bdbc02fedf34b92b05af343b4af586fd",
    "tokenizer_config.json": "f3eecd07c370ef0bf7dd3780d3cd68cf9c8b00c267e21a208ddcd8f82bfec1a6",
    "tokenizer.json": "5124ef2ead1a10a717703bc436de7f353da76d6340e4587719b42b1693707964",
}
