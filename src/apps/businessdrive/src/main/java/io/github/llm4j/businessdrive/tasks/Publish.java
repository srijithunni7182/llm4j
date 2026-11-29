package io.github.llm4j.businessdrive.tasks;

import io.github.llm4j.agent.task.TaskContext;
import io.github.llm4j.agent.task.TaskResult;
import io.github.llm4j.agent.tool.EffectPolicy;
import io.github.llm4j.businessdrive.Drive;
import io.github.llm4j.businessdrive.channels.Channel;
import io.github.llm4j.businessdrive.store.AuditLog;
import io.github.llm4j.businessdrive.store.FeatureCatalog;
import io.github.llm4j.businessdrive.store.WorkspaceData;
import io.github.llm4j.businessdrive.workspace.Workspace;
import java.util.Set;

/**
 * Publishes one post. Before it sends, code checks what no prompt can promise: the workspace is not
 * frozen, the channel is connected, the text fits the channel and carries its tracked link, and this
 * step has not already sent. The send is never repeated when its outcome is unknown. Every outcome
 * (published, refused) goes into the audit log with the exact text.
 */
public final class Publish extends DriveTask {

    /** The name the script uses. */
    public static final String NAME = "Publish";

    /** For weave: a demo drive of its own. */
    public Publish() {}

    /** Publishes through {@code drive}'s connectors. */
    public Publish(Drive drive) {
        super(drive);
    }

    @Override
    public String getName() {
        return NAME;
    }

    @Override
    public String getDescription() {
        return "Publishes one checked post on one channel, once.";
    }

    @Override
    public EffectPolicy policy() {
        return new EffectPolicy(EffectPolicy.OnUnknown.SKIP, false, 0);
    }

    @Override
    public boolean returnsOutsideContent() {
        return false;
    }

    @Override
    public Set<String> okOutcomes() {
        return Set.of("ok");
    }

    @Override
    public TaskResult run(TaskContext ctx) {
        Workspace w = workspace(ctx);
        WorkspaceData data = data(ctx);
        String channelName = ctx.requireArg("channel", String.class);
        String text = text(ctx, "text").strip();
        String feature = ctx.requireArg("feature", String.class);
        String link = ctx.requireArg("link", String.class);
        String decided = ctx.requireArg("decided", String.class);
        if (!decided.equals("person") && !decided.equals("on_its_own")) throw new IllegalArgumentException("decided is person or on_its_own, not " + decided);

        String refusal = null;
        if (data.frozen()) refusal = "the workspace is frozen: nothing is sent until an admin unfreezes it";
        else if (!drive.connectors().connected(w, channelName)) refusal = channelName + " is not connected";
        Channel channel = refusal == null ? drive.connectors().channel(w, channelName) : null;
        if (refusal == null && text.length() > channel.limit()) refusal = "the post has " + text.length() + " characters; " + channelName + " takes at most " + channel.limit();
        else if (refusal == null && !text.contains(link)) refusal = "the post does not carry its tracked link, so its results could not be counted";
        else if (refusal == null && !data.sends().claim(claimOf(ctx), drive.now())) refusal = "this step already sent its post; it is not sent twice";
        if (refusal != null) {
            audit(ctx, data, AuditLog.Kind.REFUSED, channelName, decided, feature, text, refusal);
            return TaskResult.rejected(refusal);
        }

        Channel.Receipt receipt;
        try {
            receipt = channel.publish(text);
        } catch (Channel.PublishFailed e) {
            data.sends().release(claimOf(ctx)); // refused: nothing was published
            audit(ctx, data, AuditLog.Kind.REFUSED, channelName, decided, feature, text, e.getMessage());
            return TaskResult.rejected(e.getMessage());
        }
        if (decided.equals("person")) data.trust().approved(channelName);
        else data.trust().postedOnItsOwn(channelName);
        data.catalog().markAnnounced(FeatureCatalog.keyOf(feature), drive.now());
        audit(ctx, data, AuditLog.Kind.PUBLISHED, channelName, decided, feature, text, receipt.url().isEmpty() ? receipt.id() : receipt.url());
        return TaskResult.value(receipt.url().isEmpty() ? receipt.id() : receipt.url()).with("id", receipt.id());
    }

    private static String claimOf(TaskContext ctx) {
        return "post:" + ctx.idempotencyKey();
    }

    private void audit(TaskContext ctx, WorkspaceData data, AuditLog.Kind kind, String channel, String decided, String feature, String text, String receipt) {
        data.audit().append(new AuditLog.Entry(drive.now().toString(), runId(ctx), kind, channel, decided, feature, text, AuditLog.sha256(text), drive.policies(), receipt));
    }
}
