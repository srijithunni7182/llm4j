package io.github.llm4j.businessdrive.tasks;

import io.github.llm4j.agent.task.TaskContext;
import io.github.llm4j.agent.task.TaskResult;
import io.github.llm4j.agent.tool.EffectPolicy;
import io.github.llm4j.businessdrive.Drive;
import io.github.llm4j.businessdrive.store.AuditLog;
import io.github.llm4j.businessdrive.store.TrustLedger;

/** Records that a person declined a post: the channel goes back to asking, from a streak of zero. */
public final class RecordDecline extends DriveTask {

    /** The name the script uses. */
    public static final String NAME = "RecordDecline";

    /** For weave: a demo drive of its own. */
    public RecordDecline() {}

    /** Records in {@code drive}'s workspaces. */
    public RecordDecline(Drive drive) {
        super(drive);
    }

    @Override
    public String getName() {
        return NAME;
    }

    @Override
    public String getDescription() {
        return "Records a declined post: the channel asks again from zero.";
    }

    @Override
    public EffectPolicy policy() {
        return new EffectPolicy(EffectPolicy.OnUnknown.RETRY, true, 0);
    }

    @Override
    public boolean returnsOutsideContent() {
        return false;
    }

    @Override
    public TaskResult run(TaskContext ctx) {
        String channel = ctx.requireArg("channel", String.class);
        TrustLedger.Standing s = data(ctx).trust().declined(channel);
        data(ctx).audit().append(new AuditLog.Entry(drive.now().toString(), runId(ctx), AuditLog.Kind.DECLINED, channel, "person", "", "", "", drive.policies(), "declined; " + s.declines() + " declines in all"));
        return TaskResult.ok();
    }
}
