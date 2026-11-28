package io.github.llm4j.loom.execution;

import io.github.llm4j.loom.ast.AltStmt;
import io.github.llm4j.loom.ast.ForEachStmt;
import io.github.llm4j.loom.ast.HaltStmt;
import io.github.llm4j.loom.ast.HandoffStmt;
import io.github.llm4j.loom.ast.LoopStmt;
import io.github.llm4j.loom.ast.ParallelStmt;
import io.github.llm4j.loom.ast.ReturnStmt;
import io.github.llm4j.loom.ast.RewindStmt;
import io.github.llm4j.loom.ast.RunStmt;
import io.github.llm4j.loom.ast.Statement;
import io.github.llm4j.loom.ast.StatementWalker;
import io.github.llm4j.loom.ast.WorkflowDef;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Checks for the statements that end or shape a run: {@code halt}, {@code return} and {@code x is
 * ok}.
 *
 * <ul>
 *   <li>{@code x is ok} asks whether a {@code run} step did what it was for, so {@code x} must be
 *       the result of one (an agent's answer, a person's reply and a parameter have no such thing
 *       as "ok");
 *   <li>a {@code return} cannot sit inside {@code parallel} or {@code for each}: which branch's
 *       value would the workflow hand back?;
 *   <li>a statement after a {@code halt}, {@code return} or {@code handoff} in the same block never
 *       runs.
 * </ul>
 */
final class ControlChecks {

    private static final Pattern IS_OK = Pattern.compile("(\\S+) is (?:not )?ok");

    private ControlChecks() {}

    /** The paths a condition asks {@code is ok} (or {@code is not ok}) of. */
    private static List<String> isOkPaths(String condition) {
        String cond = condition.strip();
        if (cond.startsWith("(")) {
            List<String> out = new java.util.ArrayList<>();
            collectIsOk(io.github.llm4j.loom.runtime.ConditionExpression.parseText(cond), out);
            return out;
        }
        Matcher m = IS_OK.matcher(cond);
        return m.matches() ? List.of(m.group(1)) : List.of();
    }

    private static void collectIsOk(io.github.llm4j.loom.runtime.ConditionExpression.Expr e, List<String> out) {
        if (e instanceof io.github.llm4j.loom.runtime.ConditionExpression.IsOk o) out.add(o.path());
        else if (e instanceof io.github.llm4j.loom.runtime.ConditionExpression.Not n) collectIsOk(n.part(), out);
        else if (e instanceof io.github.llm4j.loom.runtime.ConditionExpression.And a) a.parts().forEach(p -> collectIsOk(p, out));
        else if (e instanceof io.github.llm4j.loom.runtime.ConditionExpression.Or o) o.parts().forEach(p -> collectIsOk(p, out));
    }

    /**
     * {@code delegate ... -> answer} binds {@code answer_model}; a parameter or a variable the
     * workflow sets under that name would be overwritten without a word, so it is an error.
     */
    private static void modelNamesThatClash(ScriptValidator.Checker c, WorkflowDef w) {
        List<Statement> all = new java.util.ArrayList<>();
        StatementWalker.walk(w.getStatements(), all::add);
        Set<String> theirs = new HashSet<>(w.getParameters());
        for (Statement s : all) {
            if (s instanceof io.github.llm4j.loom.ast.DelegateStmt) continue;
            String name = WorkflowLint.assignedName(s);
            if (name != null) theirs.add(name);
            if (s instanceof RunStmt r && r.getVariableName() != null) theirs.add(r.getVariableName());
        }
        for (Statement s : all) {
            if (!(s instanceof io.github.llm4j.loom.ast.DelegateStmt d) || d.getVariableName() == null || d.getVariableName().contains("[")) continue;
            String model = d.getVariableName() + "_model";
            if (!theirs.contains(model)) continue;
            c.error(
                    s.getLine(),
                    "-> " + d.getVariableName(),
                    model + " is where Loom keeps the model of the agent that answered into " + d.getVariableName()
                            + ", and workflow " + w.getName() + " also uses it for a value of its own, which this step would overwrite. Rename that variable.");
        }
    }

    /**
     * A bare word where a value goes is a word ({@code kind == BILLING}). When it is also the name of
     * a variable the workflow sets, the writer almost certainly meant the variable, and the branch
     * would compare with the word instead, silently: an error, naming both ways to write it.
     */
    private static void bareWordsThatNameVariables(ScriptValidator.Checker c, WorkflowDef w) {
        List<Statement> all = new java.util.ArrayList<>();
        StatementWalker.walk(w.getStatements(), all::add);
        Set<String> names = ExtractorChecks.definedNames(w, all);
        for (Statement s : all) {
            List<String> words =
                    s instanceof AltStmt a
                            ? a.getConditionWords()
                            : s instanceof LoopStmt l
                                    ? l.getConditionWords()
                                    : s instanceof RewindStmt r ? r.getConditionWords() : List.of();
            for (String word : words) {
                if (!names.contains(head(word))) continue;
                c.error(
                        s.getLine(),
                        word,
                        word
                                + " is written where a value goes, so it is compared as the word \""
                                + word
                                + "\", but "
                                + head(word)
                                + " is also a variable of workflow "
                                + w.getName()
                                + ". Write {"
                                + word
                                + "} to compare with the variable, or \""
                                + word
                                + "\" to compare with the word.");
            }
        }
    }

    static void run(ScriptValidator.Checker c) {
        for (WorkflowDef w : c.script().getWorkflows()) {
            Set<String> runResults = new HashSet<>();
            StatementWalker.walk(
                    w.getStatements(),
                    s -> {
                        if (s instanceof RunStmt r) runResults.add(head(r.getVariableName()));
                        if (s instanceof io.github.llm4j.loom.ast.StartStmt st)
                            runResults.add(st.getTarget().name());
                        // a signal wait leaves a value that is ok only if a signal arrived (phase 34c)
                        if (s instanceof io.github.llm4j.loom.ast.SignalWaitStmt sw && sw.getResultVariable() != null)
                            runResults.add(sw.getResultVariable());
                    });
            StatementWalker.walk(
                    w.getStatements(),
                    s -> {
                        String condition =
                                s instanceof AltStmt a
                                        ? a.getCondition()
                                        : s instanceof LoopStmt l
                                                ? l.getCondition()
                                                : s instanceof RewindStmt r
                                                        ? r.getCondition()
                                                        : null;
                        if (condition == null) return;
                        for (String path : isOkPaths(condition)) {
                            if (runResults.contains(head(path))) continue;
                            c.error(
                                    s.getLine(),
                                    "(" + io.github.llm4j.loom.runtime.ConditionEvaluator.display(condition) + ")",
                                    "\"is ok\" asks about the result of a run step, and "
                                            + head(path)
                                            + " is not set by one in workflow "
                                            + w.getName()
                                            + ". Compare an agent's answer with == instead.");
                        }
                    });
            bareWordsThatNameVariables(c, w);
            modelNamesThatClash(c, w);
            StatementWalker.walk(
                    w.getStatements(),
                    s -> {
                        List<Statement> inner =
                                s instanceof ParallelStmt p
                                        ? p.getBody()
                                        : s instanceof ForEachStmt f ? f.getBody() : null;
                        if (inner == null) return;
                        StatementWalker.walk(
                                inner,
                                t -> {
                                    if (t instanceof ReturnStmt) {
                                        c.error(
                                                t.getLine(),
                                                "return",
                                                "a return inside "
                                                        + (s instanceof ParallelStmt
                                                                ? "parallel"
                                                                : "for each")
                                                        + " cannot say which branch's value the workflow hands back: set a variable in the branches and return after them");
                                    }
                                });
                    });
            unreachable(w.getStatements(), c, w);
        }
    }

    /**
     * Every block, nested ones included: a statement after one that ends the path is never reached.
     */
    private static void unreachable(
            List<Statement> block, ScriptValidator.Checker c, WorkflowDef w) {
        for (int i = 0; i < block.size(); i++) {
            Statement s = block.get(i);
            if (i + 1 < block.size()
                    && (s instanceof HaltStmt
                            || s instanceof ReturnStmt
                            || s instanceof HandoffStmt)) {
                String what =
                        s instanceof HaltStmt
                                ? "halt"
                                : s instanceof ReturnStmt ? "return" : "handoff";
                c.warn(
                        block.get(i + 1).getLine(),
                        "workflow " + w.getName(),
                        "this statement is never reached: the "
                                + what
                                + " on line "
                                + s.getLine()
                                + " ends the workflow before it");
            }
            if (s instanceof ParallelStmt)
                continue; // its statements are separate branches, not a sequence
            for (List<Statement> nested : StatementWalker.nested(s)) unreachable(nested, c, w);
        }
    }

    private static String head(String name) {
        if (name == null) return "";
        int cut = name.length();
        for (char ch : new char[] {'.', '['}) {
            int i = name.indexOf(ch);
            if (i >= 0) cut = Math.min(cut, i);
        }
        return name.substring(0, cut);
    }
}
