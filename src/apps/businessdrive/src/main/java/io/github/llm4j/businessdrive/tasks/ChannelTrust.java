package io.github.llm4j.businessdrive.tasks;

import io.github.llm4j.agent.task.TaskContext;
import io.github.llm4j.agent.task.TaskEffect;
import io.github.llm4j.agent.task.TaskResult;
import io.github.llm4j.businessdrive.Drive;
import io.github.llm4j.businessdrive.store.TrustLedger;
import io.github.llm4j.businessdrive.workspace.Workspace;
import java.util.Set;

/**
 * Whether the next post on a channel may go out without a person: {@code acts} or {@code asks},
 * from the channel's record (see {@link TrustLedger}) under the ceiling the workspace sets.
 */
public final class ChannelTrust extends DriveTask {

    /** The name the script uses. */
    public static final String NAME = "ChannelTrust";

    /** For weave: a demo drive of its own. */
    public ChannelTrust() {}

    /** Decides for {@code drive}'s workspaces. */
    public ChannelTrust(Drive drive) {
        super(drive);
    }

    @Override
    public String getName() {
        return NAME;
    }

    @Override
    public String getDescription() {
        return "Says whether a channel has earned the right to post without asking.";
    }

    @Override
    public TaskEffect effect() {
        return TaskEffect.NONE;
    }

    @Override
    public Set<String> okOutcomes() {
        return Set.of("acts", "asks");
    }

    @Override
    public TaskResult run(TaskContext ctx) {
        Workspace w = workspace(ctx);
        String channel = ctx.requireArg("channel", String.class);
        boolean ceilingAllows = w.channel(channel).map(s -> s.ceiling() == Workspace.Ceiling.ACTS).orElse(false);
        TrustLedger.Decision d = data(ctx).trust().next(channel, ceilingAllows);
        return TaskResult.outcome(d.acts() ? "acts" : "asks").reason(d.reason());
    }
}
