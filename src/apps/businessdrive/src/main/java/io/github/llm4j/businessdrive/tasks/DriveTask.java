package io.github.llm4j.businessdrive.tasks;

import io.github.llm4j.agent.task.Task;
import io.github.llm4j.agent.task.TaskContext;
import io.github.llm4j.businessdrive.Drive;
import io.github.llm4j.businessdrive.offline.Demo;
import io.github.llm4j.businessdrive.store.WorkspaceData;
import io.github.llm4j.businessdrive.workspace.Workspace;
import java.util.Objects;

/**
 * A BusinessDrive task: plain Java a workflow runs with {@code run}, which no model can call. Each
 * one works on the {@link Drive} it was given. The constructor with no arguments is for {@code weave
 * check} and {@code weave test}, which find tasks by their class: it works on a demo drive of its own,
 * in memory, with fake channels.
 */
abstract class DriveTask implements Task {

    /** The most characters of one text argument a task takes. */
    static final int MAX_TEXT = 20_000;

    final Drive drive;

    DriveTask(Drive drive) {
        this.drive = Objects.requireNonNull(drive, "drive");
    }

    DriveTask() {
        this(Demo.drive());
    }

    Workspace workspace(TaskContext ctx) {
        return drive.workspace(ctx.requireArg("workspace", String.class));
    }

    WorkspaceData data(TaskContext ctx) {
        return drive.data(ctx.requireArg("workspace", String.class));
    }

    /** The id of the run the step belongs to, for the audit log; empty when the runtime gave none. */
    static String runId(TaskContext ctx) {
        Object id = ctx.variable("_runId");
        return id == null ? "" : String.valueOf(id);
    }

    static String text(TaskContext ctx, String name) {
        String value = ctx.requireArg(name, String.class);
        if (value.length() > MAX_TEXT) throw new IllegalArgumentException("the argument " + name + " is longer than " + MAX_TEXT + " characters");
        return value;
    }
}
