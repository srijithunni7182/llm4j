package io.github.llm4j.loom.security;

import io.github.llm4j.agent.task.Task;
import io.github.llm4j.agent.task.TaskRegistry;
import io.github.llm4j.loom.ast.BroadcastStmt;
import io.github.llm4j.loom.ast.DelegateStmt;
import io.github.llm4j.loom.ast.HandoffStmt;
import io.github.llm4j.loom.ast.LoomScript;
import io.github.llm4j.loom.ast.RunStmt;
import io.github.llm4j.loom.ast.Statement;
import io.github.llm4j.loom.ast.StatementWalker;
import io.github.llm4j.loom.ast.WorkflowDef;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Which tasks hand an agent content from outside the program: a {@code run} step whose result the
 * script then writes into the agent's task as {@code {name}} or {@code {name.field}}, or an item of a
 * list it returned ({@code for each item in feed.items}, then {@code {item.text}}), or a copy of either
 * ({@code set body = page.text}). A task counts
 * unless it says its result is the program's own ({@link Task#returnsOutsideContent()} false), and
 * a task whose class the audit cannot see counts too: the audit fails closed.
 */
final class TaskData {

    private static final Pattern PLACEHOLDER = Pattern.compile("\\{([A-Za-z_][A-Za-z0-9_]*)");

    private TaskData() {}

    /** The tasks, by name, whose results reach {@code agent}'s task text in any workflow. */
    static List<String> outsideTasksGivenTo(LoomScript script, String agent) {
        Set<String> found = new LinkedHashSet<>();
        Set<String> ownData = ownDataTasks();
        for (WorkflowDef w : script.getWorkflows()) {
            List<Statement> all = new ArrayList<>();
            StatementWalker.walk(w.getStatements(), all::add);
            Map<String, String> taskOf = new LinkedHashMap<>();
            for (Statement s : all)
                if (s instanceof RunStmt r && r.getVariableName() != null)
                    taskOf.put(head(r.getVariableName()), r.getTaskName());
            if (taskOf.isEmpty()) continue;
            // an item of a list a task returned carries that task's content: for each item in feed.items
            boolean grew = true;
            while (grew) {
                grew = false;
                for (Statement s : all) {
                    if (s instanceof io.github.llm4j.loom.ast.ForEachStmt f
                            && f.getCollectionPath() != null
                            && taskOf.containsKey(head(f.getCollectionPath()))
                            && !taskOf.containsKey(f.getItemName())) {
                        taskOf.put(f.getItemName(), taskOf.get(head(f.getCollectionPath())));
                        grew = true;
                    }
                    // a copy carries what it copies: set body = page.text, set note = "From {page.title}"
                    if (s instanceof io.github.llm4j.loom.ast.SetStmt set && !taskOf.containsKey(set.getName())) {
                        String from = copiedFrom(set.getValue(), taskOf);
                        if (from != null) {
                            taskOf.put(set.getName(), from);
                            grew = true;
                        }
                    }
                }
            }
            for (Statement s : all) {
                String payload = payloadFor(s, agent);
                if (payload == null) continue;
                Matcher m = PLACEHOLDER.matcher(payload);
                while (m.find()) {
                    String task = taskOf.get(m.group(1));
                    if (task != null && !ownData.contains(task)) found.add(task);
                }
            }
        }
        return List.copyOf(found);
    }

    /** The task a value's references lead to, or null: a variable it names or a {placeholder} in its text. */
    private static String copiedFrom(io.github.llm4j.loom.ast.ValueExpr value, Map<String, String> taskOf) {
        if (value instanceof io.github.llm4j.loom.ast.ValueExpr.Ref r) return taskOf.get(head(r.path()));
        if (value instanceof io.github.llm4j.loom.ast.ValueExpr.Text t) {
            Matcher m = PLACEHOLDER.matcher(t.text());
            while (m.find()) if (taskOf.containsKey(m.group(1))) return taskOf.get(m.group(1));
            return null;
        }
        if (value instanceof io.github.llm4j.loom.ast.ValueExpr.Obj o)
            for (io.github.llm4j.loom.ast.ValueExpr field : o.fields().values()) {
                String found = copiedFrom(field, taskOf);
                if (found != null) return found;
            }
        return null;
    }

    private static String payloadFor(Statement s, String agent) {
        if (s instanceof DelegateStmt d && agent.equals(d.getTargetAgent())) return d.getPayload();
        if (s instanceof HandoffStmt h && agent.equals(h.getTargetAgent())) return h.getPayload();
        if (s instanceof BroadcastStmt b && b.getTargetAgents().contains(agent)) return b.getPayload();
        return null;
    }

    /** The tasks on the class path that say their result is only the program's own data. */
    private static Set<String> ownDataTasks() {
        Set<String> out = new LinkedHashSet<>();
        try {
            for (Task t : TaskRegistry.discovered().all()) if (!t.returnsOutsideContent()) out.add(t.getName());
        } catch (RuntimeException | java.util.ServiceConfigurationError e) {
            // a task class that cannot be loaded says nothing about itself: it counts as outside
        }
        return out;
    }

    private static String head(String name) {
        int cut = name.length();
        for (char ch : new char[] {'.', '['}) {
            int i = name.indexOf(ch);
            if (i >= 0) cut = Math.min(cut, i);
        }
        return name.substring(0, cut);
    }
}
