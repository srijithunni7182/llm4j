package io.github.llm4j.loom.execution;

import io.github.llm4j.loom.ast.ExtractorDef;
import io.github.llm4j.loom.ast.ForEachStmt;
import io.github.llm4j.loom.ast.IntentClassifierDef;
import io.github.llm4j.loom.ast.LoomScript;
import io.github.llm4j.loom.ast.ProviderDef;
import io.github.llm4j.loom.ast.StatementWalker;
import io.github.llm4j.loom.ast.WorkflowDef;
import io.github.llm4j.provider.BatchCapabilities;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * What batching each model a script could batch can do, read offline from its provider's defaults:
 * for {@code weave doctor}'s batch report (docs/specs/38-batch-requests, R19). Only the models of
 * {@code extractor} and {@code intentclassifier} definitions are listed, because only {@code
 * extract} and {@code intentclassify} steps can be batched; agents' calls never are.
 */
public final class BatchReadiness {

    private BatchReadiness() {}

    /** How a model's items would run in a {@code batch for each}. */
    public enum Support {
        /** The provider's batch API, at its batch price. */
        NATIVE,
        /** Only as ordinary calls at the standard price, with {@code fallback concurrent}. */
        FALLBACK,
        /** Not at all: a decision model, or a model no provider is known to serve. */
        NOT_POSSIBLE
    }

    /**
     * One model and what it can do.
     *
     * @param kind the provider kind ({@code openai}, {@code xai}, …), or null when none is known
     */
    public record Model(String model, String kind, Support support) {
        public Model {
            Objects.requireNonNull(model, "model");
            Objects.requireNonNull(support, "support");
        }
    }

    /** The models of the script's extractors and intent classifiers, each once, in order. */
    public static List<Model> of(LoomScript script) {
        Objects.requireNonNull(script, "script");
        Set<String> models = new LinkedHashSet<>();
        for (ExtractorDef x : script.getExtractors()) if (x.getModel() != null) models.add(x.getModel());
        for (IntentClassifierDef k : script.getIntentClassifiers())
            if (k.getModel() != null) models.add(k.getModel());
        List<Model> out = new ArrayList<>();
        for (String model : models) out.add(describe(script, model));
        return List.copyOf(out);
    }

    /** True when any workflow of the script has a {@code batch for each}. */
    public static boolean batches(LoomScript script) {
        boolean[] found = {false};
        for (WorkflowDef w : script.getWorkflows())
            StatementWalker.walk(
                    w.getStatements(),
                    s -> {
                        if (s instanceof ForEachStmt f && f.isBatch()) found[0] = true;
                    });
        return found[0];
    }

    private static Model describe(LoomScript script, String model) {
        ProviderDef declared = declared(script, model);
        String kind = declared != null ? declared.getKind() : ModelKinds.kindOf(model);
        if (kind == null
                || DecisionModels.isDecisionKind(kind)
                || DecisionModels.isPerplexityDecider(model))
            return new Model(model, kind, Support.NOT_POSSIBLE);
        String name =
                declared != null ? model.substring(declared.getName().length() + 1) : bare(model);
        return new Model(
                model,
                kind,
                BatchCapabilities.of(kind, name).supported() ? Support.NATIVE : Support.FALLBACK);
    }

    private static ProviderDef declared(LoomScript script, String model) {
        for (ProviderDef p : script.getProviders())
            if (p.getName() != null && model.startsWith(p.getName() + "/")) return p;
        return null;
    }

    private static String bare(String model) {
        int slash = model.indexOf('/');
        return slash < 0 ? model : model.substring(slash + 1);
    }
}
