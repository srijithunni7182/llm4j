package io.github.llm4j.loom.explain;

import io.github.llm4j.loom.ast.AgentDef;
import io.github.llm4j.loom.ast.AltStmt;
import io.github.llm4j.loom.ast.BroadcastStmt;
import io.github.llm4j.loom.ast.BudgetDef;
import io.github.llm4j.loom.ast.CallStmt;
import io.github.llm4j.loom.ast.CheckpointStmt;
import io.github.llm4j.loom.ast.DecideStmt;
import io.github.llm4j.loom.ast.DelegateStmt;
import io.github.llm4j.loom.ast.ForEachStmt;
import io.github.llm4j.loom.ast.GuardrailStmt;
import io.github.llm4j.loom.ast.HandoffStmt;
import io.github.llm4j.loom.ast.HumanPromptStmt;
import io.github.llm4j.loom.ast.LoomScript;
import io.github.llm4j.loom.ast.LoopStmt;
import io.github.llm4j.loom.ast.NoteStmt;
import io.github.llm4j.loom.ast.ObserveStmt;
import io.github.llm4j.loom.ast.ParallelStmt;
import io.github.llm4j.loom.ast.RewindStmt;
import io.github.llm4j.loom.ast.RunStmt;
import io.github.llm4j.loom.ast.SchemaDef;
import io.github.llm4j.loom.ast.SleepStmt;
import io.github.llm4j.loom.ast.Statement;
import io.github.llm4j.loom.ast.WorkflowDef;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Describes a script in plain English, from the script alone: no model, no key, no network, and the
 * same words for the same script. It only states what the script says (which agent is asked what,
 * where a person is asked, what can spend money); it never guesses at intent.
 */
public final class ScriptExplainer {

    private static final int QUOTE = 100;

    private ScriptExplainer() {}

    /**
     * The explanation of {@code script} (or only {@code workflow} when given); {@code name} is the
     * file's name, shown at the top.
     */
    public static String explain(LoomScript script, String name, String workflow) {
        StringBuilder out = new StringBuilder();
        List<WorkflowDef> workflows =
                script.getWorkflows().stream()
                        .filter(w -> workflow == null || w.getName().equals(workflow))
                        .toList();
        out.append(name).append('\n');
        out.append("  Workflows: ")
                .append(
                        list(
                                script.getWorkflows().stream()
                                        .map(
                                                w ->
                                                        w.getName()
                                                                + "("
                                                                + String.join(
                                                                        ", ", w.getParameters())
                                                                + ")")
                                        .toList(),
                                "none"))
                .append("   Agents: ")
                .append(script.getAgents().size())
                .append('\n');
        out.append("  ").append(budget(script.getBudget(), "A run may use ")).append('\n');

        if (script.getSharedPrompt() != null || script.getSharedPromptRef() != null) {
            out.append("  Every agent is first told: ")
                    .append(
                            script.getSharedPrompt() != null
                                    ? "an inline text ("
                                            + script.getSharedPrompt().strip().length()
                                            + " characters)"
                                    : "prompt file \"" + script.getSharedPromptRef() + "\"")
                    .append(".\n");
        }

        out.append("\nAgents\n");
        if (script.getAgents().isEmpty()) out.append("  none\n");
        for (AgentDef a : script.getAgents()) out.append("  ").append(agent(a)).append('\n');

        Facts facts = new Facts();
        for (WorkflowDef w : workflows) {
            out.append('\n')
                    .append(w.getName())
                    .append('(')
                    .append(String.join(", ", w.getParameters()))
                    .append(")\n");
            if (w.getStatements().isEmpty()) out.append("  It has no steps.\n");
            steps(w.getStatements(), 1, true, out, facts);
        }

        out.append("\nWorth knowing\n");
        out.append("  - ")
                .append(
                        facts.models == 0
                                ? "No step asks a model."
                                : facts.models
                                        + " step"
                                        + (facts.models == 1 ? " asks" : "s ask")
                                        + " a model.")
                .append('\n');
        int plain = facts.tasks - facts.modelTasks;
        if (plain > 0)
            out.append("  - ")
                    .append(plain)
                    .append(" step")
                    .append(plain == 1 ? " runs" : "s run")
                    .append(" plain code (a task), with no model.\n");
        if (facts.modelTasks > 0)
            out.append("  - ")
                    .append(facts.modelTasks)
                    .append(" step")
                    .append(facts.modelTasks == 1 ? " runs" : "s run")
                    .append(" code (a task) that asks a model.\n");
        out.append("  - ")
                .append(
                        facts.people == 0
                                ? "No person is asked anything."
                                : "A person is asked at "
                                        + facts.people
                                        + " step"
                                        + (facts.people == 1 ? "" : "s")
                                        + ".")
                .append('\n');
        outputLimits(script, out);
        List<String> approving =
                script.getAgents().stream()
                        .filter(a -> a.isApproveAll() || !a.getApprove().isEmpty())
                        .map(AgentDef::getName)
                        .toList();
        if (!approving.isEmpty())
            out.append("  - A person is asked before a tool is used by: ")
                    .append(String.join(", ", approving))
                    .append(".\n");
        List<String> withTools =
                script.getAgents().stream()
                        .filter(a -> !a.getTools().isEmpty())
                        .map(AgentDef::getName)
                        .toList();
        if (!withTools.isEmpty())
            out.append("  - Agents with tools: ")
                    .append(String.join(", ", withTools))
                    .append(". Run weave audit to see what they can reach.\n");
        toolEffects(script, out);
        List<String> steerable =
                script.getAgents().stream()
                        .filter(AgentDef::isSteerable)
                        .map(AgentDef::getName)
                        .toList();
        if (!steerable.isEmpty())
            out.append("  - A person may steer, while they work: ")
                    .append(String.join(", ", steerable))
                    .append(".\n");
        for (var sup : script.getSupervisions()) {
            List<String> rules = new ArrayList<>();
            for (var rule : sup.getRules()) {
                List<String> does = new ArrayList<>();
                for (var a : rule.getActions()) {
                    does.add(
                            switch (a.kind()) {
                                case STEER -> "tell it \""
                                        + a.text()
                                        + "\""
                                        + (rule.isOnce() ? " (once)" : "");
                                case WRAP_UP -> "ask it to finish with what it has";
                                case CANCEL -> "stop it"
                                        + (a.outcome() == null
                                                ? ""
                                                : " and " + a.outcome().phrase());
                            });
                }
                rules.add("when " + rule.describe() + ": " + String.join(", then ", does));
            }
            out.append("  - ")
                    .append(sup.getAgent())
                    .append(" is watched by rules (no model involved): ")
                    .append(String.join("; ", rules))
                    .append(".\n");
        }
        if (script.getIntervention() != null && !script.getIntervention().getByReason().isEmpty()) {
            List<String> rules = new ArrayList<>();
            script.getIntervention()
                    .getByReason()
                    .forEach(
                            (reason, outcome) ->
                                    rules.add("stopped for " + reason + ": " + outcome.phrase()));
            out.append("  - When an agent is stopped and the step says nothing, ")
                    .append(String.join("; ", rules))
                    .append(".\n");
        }
        if (facts.loops > 0)
            out.append("  - ")
                    .append(facts.loops)
                    .append(" loop")
                    .append(facts.loops == 1 ? " is" : "s are")
                    .append(" bounded by a maximum.\n");
        return out.toString();
    }

    private static final class Facts {
        int models;
        int tasks;
        int modelTasks;
        int people;
        int loops;
    }

    private static String agent(AgentDef a) {
        List<String> parts = new ArrayList<>();
        parts.add(a.getModel() == null ? "no model named" : a.getModel());
        if (a.getTemperature() != null) parts.add("temperature " + trim(a.getTemperature()));
        if (a.getPromptRef() != null) parts.add("prompt file \"" + a.getPromptRef() + "\"");
        else if (a.getSystemPrompt() != null && !a.getSystemPrompt().isBlank())
            parts.add("an inline prompt");
        parts.add(a.getTools().isEmpty() ? "no tools" : "tools " + String.join(", ", a.getTools()));
        if (a.isApproveAll()) parts.add("a person approves every tool call");
        else if (!a.getApprove().isEmpty())
            parts.add("a person approves " + String.join(", ", a.getApprove()));
        if (a.getGrounding() != null)
            parts.add(
                    "searches the web inside its model calls"
                            + (a.getGrounding().getAllow().isEmpty()
                                    ? ""
                                    : " (only "
                                            + String.join(", ", a.getGrounding().getAllow())
                                            + ")")
                            + (a.getGrounding().getMaxSearches() == null
                                    ? ""
                                    : ", at most "
                                            + a.getGrounding().getMaxSearches()
                                            + " searches a call"));
        parts.add(
                switch (a.getTranscriptMode()) {
                    case ALL -> "sees everything said before it";
                    case OWN -> "sees only its own earlier exchanges";
                    case NONE -> "sees nothing said before it";
                });
        if (a.isSharedPromptExcluded()) parts.add("is left out of the shared prompt");
        if (a.isSteerable())
            parts.add(
                    "a person may steer it while it works"
                            + (a.isStreaming() ? "" : " (slowly: it does not stream)"));
        if (a.getGuard() != null && a.getGuard().getPii() != null)
            parts.add("personal data " + a.getGuard().getPii());
        return a.getName() + ": " + String.join("; ", parts) + ".";
    }

    /**
     * With a token or cost budget on the run, each agent's answers are sent with a limit; say what
     * it is and where it comes from, because a limit nobody chose once cut answers short in
     * silence.
     */
    /**
     * One line per declared tool: what it does to the world and whether the developer said so or
     * Loom assumed it, so an assumption can be seen and replaced with {@code effect:}.
     */
    private static void toolEffects(LoomScript script, StringBuilder out) {
        java.util.Map<String, io.github.llm4j.loom.ast.ToolDef> declared =
                new java.util.LinkedHashMap<>();
        script.getTools().forEach(t -> declared.put(t.getName(), t));
        for (io.github.llm4j.loom.ast.ToolDef t : script.getTools()) {
            io.github.llm4j.loom.security.Capabilities c =
                    io.github.llm4j.loom.security.Capabilities.resolve(
                            t.getName(), declared, java.util.Map.of());
            out.append("  - Tool ")
                    .append(t.getName())
                    .append(": ")
                    .append(c.level().name().toLowerCase(java.util.Locale.ROOT))
                    .append(" (")
                    .append(c.effectSource().name().toLowerCase(java.util.Locale.ROOT))
                    .append(
                            c.effectSource()
                                            == io.github.llm4j.loom.security.Capabilities
                                                    .EffectSource.ASSUMED
                                    ? "; say what it does with effect: none | reads | changes"
                                    : "")
                    .append(").\n");
        }
    }

    private static void outputLimits(LoomScript script, StringBuilder out) {
        BudgetDef run = script.getBudget();
        boolean runLimitsOutput = run != null && (run.getTokens() != null || run.getCost() != null);
        io.github.llm4j.context.ContextWindows windows =
                io.github.llm4j.context.ContextWindows.defaults();
        for (AgentDef agent : script.getAgents()) {
            BudgetDef own = agent.getBudget();
            boolean ownLimitsOutput =
                    own != null && (own.getTokens() != null || own.getCost() != null);
            if (own != null && own.getPerCall() != null) {
                out.append(
                        String.format(
                                Locale.ROOT,
                                "  - %s may write up to %,d tokens per answer (its per_call).%n",
                                agent.getName(),
                                own.getPerCall()));
                continue;
            }
            if (!runLimitsOutput && !ownLimitsOutput) continue;
            long known =
                    agent.getModel() == null
                            ? 0
                            : windows.window(agent.getModel())
                                    .map(io.github.llm4j.context.ContextWindow::reservedForOutput)
                                    .orElse(0);
            out.append(
                    String.format(
                            Locale.ROOT,
                            "  - %s may write up to %,d tokens per answer (%s; the budget can lower it)."
                                    + " Set per_call to choose.%n",
                            agent.getName(),
                            Math.min(
                                    known > 0
                                            ? known
                                            : io.github.llm4j.budget.BudgetSet.DEFAULT_OUTPUT,
                                    io.github.llm4j.budget.BudgetSet.UNSPECIFIED_HOLD),
                            known > 0 && known <= io.github.llm4j.budget.BudgetSet.UNSPECIFIED_HOLD
                                    ? "the model's maximum"
                                    : known > 0
                                            ? "the most held for a call with no per_call, less than the model's maximum"
                                            : "the default, the model's maximum is not known"));
        }
    }

    private static String budget(BudgetDef b, String lead) {
        if (b == null) return "No budget is set (a run has no limit of its own).";
        List<String> limits = new ArrayList<>();
        if (b.getTokens() != null)
            limits.add(String.format(Locale.ROOT, "%,d tokens", b.getTokens()));
        if (b.getCalls() != null) limits.add(b.getCalls() + " model calls");
        if (b.getSearches() != null) limits.add(b.getSearches() + " web searches");
        if (b.getCost() != null) limits.add(b.getCost().toPlainString() + " in cost");
        return limits.isEmpty()
                ? "A budget is set without limits."
                : "Budget: " + lead + String.join(" and ", limits) + ".";
    }

    /**
     * Top-level steps are numbered; steps inside a branch, loop or handler are bulleted under the
     * line that introduces them.
     */
    private static void steps(
            List<Statement> body, int indent, boolean numbered, StringBuilder out, Facts facts) {
        int n = 0;
        for (Statement s : body) {
            n++;
            out.append("  ".repeat(indent))
                    .append(numbered ? n + ". " : "- ")
                    .append(describe(s, facts))
                    .append('\n');
            nested(s, indent + 1, out, facts);
        }
    }

    private static void nested(Statement s, int indent, StringBuilder out, Facts facts) {
        String pad = "  ".repeat(indent);
        if (s instanceof AltStmt alt) {
            steps(alt.getIfBranch(), indent, false, out, facts);
            if (!alt.getElseBranch().isEmpty()) {
                out.append("  ".repeat(indent - 1)).append("- Otherwise:\n");
                steps(alt.getElseBranch(), indent, false, out, facts);
            }
        } else if (s instanceof LoopStmt loop) {
            steps(loop.getBody(), indent, false, out, facts);
            if (!loop.getOnExhausted().isEmpty()) {
                out.append(pad).append("- If the limit is reached without that happening:\n");
                steps(loop.getOnExhausted(), indent + 1, false, out, facts);
            }
        } else if (s instanceof ForEachStmt each) {
            steps(each.getBody(), indent, false, out, facts);
        } else if (s instanceof ParallelStmt par) {
            steps(par.getBody(), indent, false, out, facts);
        } else if (s instanceof DelegateStmt d
                && (!d.getOnFailure().isEmpty() || d.hasOnStopped())) {
            if (!d.getOnFailure().isEmpty()) {
                out.append(pad).append("- If it fails:\n");
                steps(d.getOnFailure(), indent + 1, false, out, facts);
            }
            if (d.hasOnStopped()) {
                out.append(pad).append("- If someone stops it:\n");
                steps(d.getOnStopped(), indent + 1, false, out, facts);
            }
        } else if (s instanceof RunStmt r && !r.getOnFailure().isEmpty()) {
            out.append(pad).append("- If it fails:\n");
            steps(r.getOnFailure(), indent + 1, false, out, facts);
        } else if (s instanceof GuardrailStmt g) {
            steps(g.getBody(), indent, false, out, facts);
            if (!g.getOnViolation().isEmpty()) {
                out.append(pad).append("- If the check is violated:\n");
                steps(g.getOnViolation(), indent + 1, false, out, facts);
            }
        }
    }

    /** A condition as written in the script, said in words. */
    private static String say(String condition) {
        return condition
                .replace(" is not ok", " did not do what it was for")
                .replace(" is ok", " did what it was for")
                .replace("==", " is ")
                .replace("!=", " is not ")
                .replace("&&", " and ")
                .replace("||", " or ")
                .replaceAll("\\s+", " ")
                .strip();
    }

    /** A value a script writes, in words. */
    private static String say(io.github.llm4j.loom.ast.ValueExpr v) {
        if (v instanceof io.github.llm4j.loom.ast.ValueExpr.Text t) return quote(t.text());
        if (v instanceof io.github.llm4j.loom.ast.ValueExpr.Num n) return n.literal();
        if (v instanceof io.github.llm4j.loom.ast.ValueExpr.Random r) return "a random text of " + r.length() + " letters and digits";
        if (v instanceof io.github.llm4j.loom.ast.ValueExpr.Bool b)
            return String.valueOf(b.value());
        if (v instanceof io.github.llm4j.loom.ast.ValueExpr.Ref r) return r.path();
        io.github.llm4j.loom.ast.ValueExpr.Obj o = (io.github.llm4j.loom.ast.ValueExpr.Obj) v;
        return "{"
                + o.fields().entrySet().stream()
                        .map(f -> f.getKey() + ": " + say(f.getValue()))
                        .collect(java.util.stream.Collectors.joining(", "))
                + "}";
    }

    private static String describe(Statement s, Facts facts) {
        if (s instanceof DelegateStmt d) {
            facts.models++;
            String text =
                    d.getTargetAgent()
                            + " is asked: "
                            + quote(d.getPayload())
                            + kept(d.getVariableName());
            if (d.getExpecting() != null)
                text += " It must answer in a set shape" + shape(d.getExpecting()) + ".";
            if (d.getRetryCount() > 0)
                text +=
                        " It is retried up to "
                                + d.getRetryCount()
                                + " time"
                                + (d.getRetryCount() == 1 ? "" : "s")
                                + " if it fails.";
            return text;
        }
        if (s instanceof BroadcastStmt b) {
            facts.models += Math.max(1, b.getTargetAgents().size());
            return "Every one of "
                    + String.join(", ", b.getTargetAgents())
                    + " is asked: "
                    + quote(b.getPayload())
                    + kept(b.getVariableName());
        }
        if (s instanceof HandoffStmt h) {
            facts.models++;
            return "The work is handed to "
                    + h.getTargetAgent()
                    + ", which ends this path: "
                    + quote(h.getPayload());
        }
        if (s instanceof HumanPromptStmt h) {
            facts.people++;
            return "A person is asked: " + quote(h.getMessage()) + kept(h.getVariableName());
        }
        String childSentence = ChildSentences.of(s);
        if (childSentence != null) return childSentence;
        if (s instanceof NoteStmt n) return "A note is shown: " + quote(n.getMessage());
        if (s instanceof io.github.llm4j.loom.ast.HaltStmt h)
            return "The run stops here, saying: " + quote(h.getMessage());
        if (s instanceof io.github.llm4j.loom.ast.SetStmt set)
            return set.getName() + " is set to " + say(set.getValue());
        if (s instanceof io.github.llm4j.loom.ast.ReturnStmt r)
            return "The workflow ends here and hands back " + say(r.getValue());
        if (s instanceof SleepStmt z)
            return "The workflow sleeps for " + z.getText() + ", then carries on";
        if (s instanceof RunStmt r) {
            facts.tasks++;
            if (r.getModel() != null) facts.modelTasks++;
            return "The task "
                    + r.getTaskName()
                    + " runs ("
                    + (r.getModel() == null
                            ? "plain code, no model"
                            : "plain code that asks the model " + r.getModel())
                    + ")"
                    + kept(r.getVariableName());
        }
        if (s instanceof CallStmt c)
            return "The workflow " + c.getWorkflowName() + " is run" + kept(c.getResultVariable());
        if (s instanceof AltStmt a) return "If " + say(a.getCondition()) + ":";
        if (s instanceof LoopStmt l) {
            facts.loops++;
            return "Repeat, at most "
                    + l.getMaxIterations()
                    + " time"
                    + (l.getMaxIterations() == 1 ? "" : "s")
                    + ", until "
                    + say(l.getCondition())
                    + ":";
        }
        if (s instanceof ForEachStmt f)
            return (f.isParallel() ? "For each " : "For each ")
                    + f.getItemName()
                    + " in "
                    + f.getCollectionPath()
                    + (f.isParallel() ? " (at the same time):" : ":");
        if (s instanceof ParallelStmt) return "At the same time:";
        if (s instanceof CheckpointStmt c)
            return "A checkpoint named " + c.getName() + " is saved.";
        if (s instanceof io.github.llm4j.loom.ast.OutcomeStmt o) {
            return switch (o.getKind()) {
                case USE_PARTIAL -> "Keep what the agent had so far, marked as incomplete.";
                case SKIP -> "Skip the step: it produces nothing and the run goes on.";
                case DISCARD -> "Drop the step quietly, as if it had never run.";
                case RETRY -> "Run the step again (only if the agent has changed nothing outside the run).";
                case SUSPEND -> "Pause the run until it is resumed; the step starts again then.";
                case CONCLUDE -> "End the run here.";
                case ASK -> "Ask a person what to do.";
            };
        }
        if (s instanceof RewindStmt r)
            return "Go back to "
                    + r.getTarget()
                    + (r.getCondition() == null ? "" : " when " + say(r.getCondition()))
                    + ", at most "
                    + r.getAtMost()
                    + " time"
                    + (r.getAtMost() == 1 ? "" : "s")
                    + ".";
        if (s instanceof DecideStmt d) {
            facts.people++;
            return "The decision " + d.getDecision() + " is made" + kept(d.getVariable());
        }
        if (s instanceof GuardrailStmt g) return "A " + g.getType() + " check applies to:";
        if (s instanceof ObserveStmt o)
            return "The value of " + o.getExpression() + " is recorded as " + quote(o.getLabel());
        return "A "
                + s.getClass().getSimpleName().replace("Stmt", "").toLowerCase(Locale.ROOT)
                + " step.";
    }

    private static String kept(String variable) {
        return variable == null || variable.isBlank() || variable.startsWith("{")
                ? "."
                : ". The answer is kept as " + variable + ".";
    }

    private static String shape(SchemaDef schema) {
        if (schema.getFields() != null && !schema.getFields().isEmpty())
            return " with " + String.join(", ", schema.getFields().keySet());
        return "";
    }

    private static String quote(String text) {
        String one = text == null ? "" : text.replace("\\n", " ").replaceAll("\\s+", " ").strip();
        if (one.length() > QUOTE) {
            int cut = one.lastIndexOf(' ', QUOTE);
            one = one.substring(0, cut > QUOTE / 2 ? cut : QUOTE) + " …";
        }
        return "\"" + one + "\"";
    }

    private static String trim(double d) {
        return d == Math.rint(d) ? String.valueOf((long) d) : String.valueOf(d);
    }

    private static String list(List<String> items, String none) {
        return items.isEmpty() ? none : String.join(", ", items);
    }
}
