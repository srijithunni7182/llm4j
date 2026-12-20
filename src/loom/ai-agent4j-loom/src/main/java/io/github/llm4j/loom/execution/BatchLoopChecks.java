package io.github.llm4j.loom.execution;

import io.github.llm4j.loom.ast.ExtractStmt;
import io.github.llm4j.loom.ast.ExtractorDef;
import io.github.llm4j.loom.ast.ForEachStmt;
import io.github.llm4j.loom.ast.IntentClassifierDef;
import io.github.llm4j.loom.ast.IntentClassifyStmt;
import io.github.llm4j.loom.ast.Statement;
import io.github.llm4j.loom.ast.StatementWalker;
import io.github.llm4j.loom.ast.WorkflowDef;
import java.util.ArrayList;
import java.util.List;

/**
 * The checks of {@code batch for each} (docs/specs/38-batch-requests, R22). {@link #structure}:
 * its body is one stateless step that stores into the map form. {@link #capability}: the step's
 * model can go on its provider's batch API, read offline, unless the loop says {@code fallback
 * concurrent}. Each message names the line and says what to write.
 */
final class BatchLoopChecks {

    private BatchLoopChecks() {}

    /** The body: exactly one extract or intentclassify, storing into {@code results[key]}. */
    static void structure(ScriptValidator.Checker c) {
        for (ForEachStmt loop : loops(c)) {
            String who = "batch for each " + loop.getItemName();
            List<Statement> body = loop.getBody();
            Statement step = body.size() == 1 ? body.get(0) : null;
            String variable =
                    step instanceof ExtractStmt x
                            ? x.getVariableName()
                            : step instanceof IntentClassifyStmt k ? k.getVariableName() : null;
            if (variable == null) {
                c.error(
                        body.isEmpty() ? loop.getLine() : lineOf(body.get(body.size() == 1 ? 0 : 1), loop),
                        who,
                        "takes exactly one step, an extract or an intentclassify, because only an"
                                + " independent single call can be batched; write several steps as several"
                                + " batch for each loops in a row");
                continue;
            }
            if (!(variable.endsWith("]") && variable.indexOf('[') > 0)) {
                c.error(
                        lineOf(step, loop),
                        who,
                        "stores each item's answer into the map form, as in -> results["
                                + loop.getItemName()
                                + ".id], not -> "
                                + variable);
            }
            if (step instanceof IntentClassifyStmt k) {
                IntentClassifierDef def = c.script().findIntentClassifier(k.getClassifier());
                if (def != null && def.getSamples() > 1)
                    c.error(
                            lineOf(step, loop),
                            who,
                            "a batched intentclassify asks one sample per item; intentclassifier "
                                    + def.getName()
                                    + " has samples: "
                                    + def.getSamples());
            }
        }
    }

    /**
     * The step's model must batch natively on its provider, read offline, unless the loop says
     * {@code fallback concurrent}.
     */
    static void capability(ScriptValidator.Checker c, ExecutorValidation.Host host) {
        for (ForEachStmt loop : loops(c)) {
            if (loop.isFallbackConcurrent() || loop.getBody().size() != 1) continue;
            Statement step = loop.getBody().get(0);
            String model = modelOf(c, step);
            if (model == null) continue;
            if (step instanceof IntentClassifyStmt k
                    && !chatModel(host, c.script().findIntentClassifier(k.getClassifier()))) {
                c.error(
                        lineOf(step, loop),
                        "batch for each " + loop.getItemName(),
                        "intentclassify "
                                + k.getClassifier()
                                + " does not classify with a chat model ("
                                + model
                                + "), so it cannot be batched; add fallback concurrent after the list to run"
                                + " it as ordinary calls");
                continue;
            }
            io.github.llm4j.loom.ast.ProviderDef declared = host.declaredProvider(model);
            String kind = declared != null ? declared.getKind() : ModelKinds.kindOf(model);
            String name = declared != null ? model.substring(declared.getName().length() + 1) : bare(model);
            if (io.github.llm4j.provider.BatchCapabilities.of(kind, name).supported()) continue;
            c.error(
                    lineOf(step, loop),
                    "batch for each " + loop.getItemName(),
                    model
                            + " ("
                            + (kind == null ? "an unknown provider" : "the " + kind + " provider")
                            + ") has no batch API llm4j sends to natively, so nothing would be saved; add"
                            + " fallback concurrent after the list to run the items as ordinary calls at"
                            + " the standard price, or use a model whose provider batches");
        }
    }

    private static boolean chatModel(ExecutorValidation.Host host, IntentClassifierDef def) {
        if (def == null) return false;
        String model = def.getModel();
        io.github.llm4j.loom.ast.ProviderDef declared = host.declaredProvider(model);
        if (declared != null) return !DecisionModels.isDecisionKind(declared.getKind());
        String kind = ModelKinds.kindOf(model);
        return !"jev".equals(kind) && !DecisionModels.isPerplexityDecider(model);
    }

    private static String modelOf(ScriptValidator.Checker c, Statement step) {
        if (step instanceof ExtractStmt x) {
            ExtractorDef def = c.script().findExtractor(x.getExtractor());
            return def == null ? null : def.getModel();
        }
        if (step instanceof IntentClassifyStmt k) {
            IntentClassifierDef def = c.script().findIntentClassifier(k.getClassifier());
            return def == null ? null : def.getModel();
        }
        return null;
    }

    /** {@code openai/gpt-4o-mini} is {@code gpt-4o-mini} to the provider. */
    private static String bare(String model) {
        int slash = model.indexOf('/');
        return slash < 0 ? model : model.substring(slash + 1);
    }

    private static int lineOf(Statement s, ForEachStmt loop) {
        return s instanceof io.github.llm4j.loom.ast.LocatedStatement l && l.getLine() > 0
                ? l.getLine()
                : loop.getLine();
    }

    private static List<ForEachStmt> loops(ScriptValidator.Checker c) {
        List<ForEachStmt> loops = new ArrayList<>();
        for (WorkflowDef w : c.script().getWorkflows()) {
            StatementWalker.walk(
                    w.getStatements(),
                    s -> {
                        if (s instanceof ForEachStmt f && f.isBatch()) loops.add(f);
                    });
        }
        return loops;
    }
}
