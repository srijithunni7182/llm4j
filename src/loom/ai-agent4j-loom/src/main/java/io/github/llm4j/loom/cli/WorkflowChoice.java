package io.github.llm4j.loom.cli;

import io.github.llm4j.loom.ast.LoomScript;
import io.github.llm4j.loom.ast.WorkflowDef;
import io.github.llm4j.loom.execution.LoomLoader;
import java.nio.file.Path;
import java.util.List;

/**
 * Which workflow {@code weave run} runs: the one named with {@code -w}; else {@code Main}; else the
 * script's only workflow. A name the script does not have, or a choice among several, is said in
 * one line that lists the workflows, never as a stack trace.
 */
final class WorkflowChoice {

    private static final String DEFAULT = "Main";

    private WorkflowChoice() {}

    /**
     * The workflow to run, or null after saying why there is none.
     *
     * @param asked what {@code -w} named, or null
     */
    static String choose(Path script, String asked, WeaveEnv env) {
        LoomScript loaded;
        try {
            loaded = new LoomLoader().load(script.toString());
        } catch (Exception e) {
            // the run itself reports a script that does not load, with its usual message
            return asked != null ? asked : DEFAULT;
        }
        List<String> names = loaded.getWorkflows().stream().map(WorkflowDef::getName).toList();
        if (asked != null) {
            if (names.contains(asked)) return asked;
            env.err().println("Error: " + script.getFileName() + " has no workflow named " + asked + ". " + listed(names));
            return null;
        }
        if (names.contains(DEFAULT)) return DEFAULT;
        if (names.size() == 1) return names.get(0);
        env.err().println("Error: " + script.getFileName() + " has no workflow named Main. " + listed(names) + " Choose one with -w NAME.");
        return null;
    }

    private static String listed(List<String> names) {
        return names.isEmpty() ? "It has no workflow." : "Its workflows: " + String.join(", ", names) + ".";
    }
}
