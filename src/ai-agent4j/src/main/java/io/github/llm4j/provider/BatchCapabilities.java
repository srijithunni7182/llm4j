package io.github.llm4j.provider;

import io.github.llm4j.batch.BatchCapability;
import io.github.llm4j.provider.openai.Dialect;

/**
 * What batch API a kind of provider offers for a model, as the provider would build it from its
 * defaults, known without a key or a network call: for layers that must check a configuration
 * before running it (Loom's {@code weave check} of a {@code batch for each},
 * docs/specs/38-batch-requests, R22). The answer is the one the provider constructed with no batch
 * setting of its own gives from {@code batchProvider()}; a provider switched on in code (with
 * {@code withBatch}) can do more than this says.
 */
public final class BatchCapabilities {

    private BatchCapabilities() {}

    /**
     * What a provider of this kind accepts in a batch for {@code model}, or {@link
     * BatchCapability#NONE} when it cannot batch it natively. {@code kind} is the name used in a
     * script ({@code openai}, {@code xai}, {@code gemini}, {@code anthropic}, …).
     */
    public static BatchCapability of(String kind, String model) {
        if (kind == null) return BatchCapability.NONE;
        Dialect dialect =
                switch (kind) {
                    case "openai" -> Dialect.OPENAI;
                    case "xai" -> Dialect.XAI;
                    case "kimi" -> Dialect.KIMI;
                    case "qwen" -> Dialect.QWEN;
                    case "sarvam" -> Dialect.SARVAM;
                    case "generic" -> Dialect.GENERIC;
                    default -> null;
                };
        return dialect == null ? BatchCapability.NONE : dialect.batchCapability(model);
    }
}
