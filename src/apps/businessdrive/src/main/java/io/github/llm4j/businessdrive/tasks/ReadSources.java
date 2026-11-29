package io.github.llm4j.businessdrive.tasks;

import io.github.llm4j.agent.task.TaskContext;
import io.github.llm4j.agent.task.TaskEffect;
import io.github.llm4j.agent.task.TaskNotPerformed;
import io.github.llm4j.agent.task.TaskResult;
import io.github.llm4j.businessdrive.Drive;
import io.github.llm4j.businessdrive.sources.SourceReader;
import io.github.llm4j.businessdrive.workspace.Workspace;
import java.util.ArrayList;
import java.util.List;

/**
 * Reads every source of a workspace. The text it returns is untrusted: it is what the product's
 * pages say, and a page may hold text addressed to a model. A source that cannot be read is listed
 * and the rest are used; when none can be read the step fails and may be tried again.
 */
public final class ReadSources extends DriveTask {

    /** The name the script uses. */
    public static final String NAME = "ReadSources";

    /** The most text handed on from all sources together. */
    public static final int MAX_TOTAL = 60_000;

    /** For weave: a demo drive of its own. */
    public ReadSources() {}

    /** Reads through {@code drive}'s connectors. */
    public ReadSources(Drive drive) {
        super(drive);
    }

    @Override
    public String getName() {
        return NAME;
    }

    @Override
    public String getDescription() {
        return "Reads the product's own sources (GitHub, website, Facebook, Instagram) as labelled text.";
    }

    @Override
    public TaskEffect effect() {
        return TaskEffect.READS;
    }

    @Override
    public boolean returnsOutsideContent() {
        return true;
    }

    @Override
    public TaskResult run(TaskContext ctx) {
        Workspace w = workspace(ctx);
        StringBuilder text = new StringBuilder();
        List<String> read = new ArrayList<>();
        List<String> failed = new ArrayList<>();
        for (Workspace.Source source : w.sources()) {
            try {
                SourceReader.Reading reading = drive.connectors().sources().read(source);
                String labelled = reading.labelled();
                if (text.length() + labelled.length() > MAX_TOTAL) {
                    failed.add(source.location() + " (left out: the sources together are over " + MAX_TOTAL + " characters)");
                    continue;
                }
                text.append(labelled).append('\n');
                read.add(reading.address());
            } catch (RuntimeException e) {
                failed.add(source.location() + " (" + e.getMessage() + ")");
            }
        }
        if (read.isEmpty()) throw new TaskNotPerformed("no source of workspace " + w.id() + " could be read: " + String.join("; ", failed));
        return TaskResult.ok().with("text", text.toString()).with("read", read).with("failed", failed);
    }
}
