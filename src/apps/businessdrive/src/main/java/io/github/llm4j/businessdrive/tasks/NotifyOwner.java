package io.github.llm4j.businessdrive.tasks;

import io.github.llm4j.agent.task.TaskContext;
import io.github.llm4j.agent.task.TaskResult;
import io.github.llm4j.agent.tool.EffectPolicy;
import io.github.llm4j.businessdrive.Drive;
import io.github.llm4j.businessdrive.Reports;
import io.github.llm4j.businessdrive.channels.Channel;
import io.github.llm4j.businessdrive.channels.Mailer;
import io.github.llm4j.businessdrive.store.AuditLog;
import io.github.llm4j.businessdrive.store.WorkspaceData;
import io.github.llm4j.businessdrive.workspace.Workspace;
import java.time.ZoneOffset;
import java.time.temporal.IsoFields;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Emails the workspace's owner: a warning when credits are low, a notice when they are used up and
 * runs are paused, and the weekly report. Each is sent at most once per period (a credit notice once
 * a month, a report once an ISO week), however many runs ask. The text is code's: no model writes it.
 */
public final class NotifyOwner extends DriveTask {

    /** The name the script uses. */
    public static final String NAME = "NotifyOwner";

    /** For weave: a demo drive of its own. */
    public NotifyOwner() {}

    /** Notifies through {@code drive}'s connectors. */
    public NotifyOwner(Drive drive) {
        super(drive);
    }

    @Override
    public String getName() {
        return NAME;
    }

    @Override
    public String getDescription() {
        return "Emails the owner a credit warning or the weekly report, once per period.";
    }

    @Override
    public EffectPolicy policy() {
        return new EffectPolicy(EffectPolicy.OnUnknown.SKIP, true, 0);
    }

    @Override
    public boolean returnsOutsideContent() {
        return false;
    }

    @Override
    public Set<String> okOutcomes() {
        return Set.of("ok", "already_sent");
    }

    @Override
    public TaskResult run(TaskContext ctx) {
        Workspace w = workspace(ctx);
        WorkspaceData data = data(ctx);
        String kind = ctx.requireArg("kind", String.class);
        Map.Entry<String, String> message = switch (kind) {
            case "credits_low" -> Map.entry("Credits are running low for " + w.name(),
                    "BusinessDrive has used most of this month's credit allowance for " + w.name() + ".\n\n" + Reports.weekly(drive, w));
            case "credits_exhausted" -> Map.entry("Campaigns are paused: more credits needed for " + w.name(),
                    "BusinessDrive has used this month's credit allowance for " + w.name()
                            + " and has paused its campaigns. Raise the allowance in the workspace settings to resume them, or they start again next month.\n\n" + Reports.weekly(drive, w));
            case "weekly_report" -> Map.entry("Your weekly BusinessDrive report for " + w.name(), Reports.weekly(drive, w));
            default -> throw new IllegalArgumentException("there is no notice called " + kind);
        };
        String period = kind.equals("weekly_report")
                ? drive.now().atZone(ZoneOffset.UTC).get(IsoFields.WEEK_BASED_YEAR) + "-W" + drive.now().atZone(ZoneOffset.UTC).get(IsoFields.WEEK_OF_WEEK_BASED_YEAR)
                : drive.month().toString();
        Optional<Mailer> mailer = drive.connectors().mailer(w);
        if (mailer.isEmpty()) {
            audit(ctx, data, AuditLog.Kind.REFUSED, message.getKey(), "no email provider is connected, so the owner was not emailed");
            return TaskResult.rejected("no email provider is connected, so the owner was not emailed");
        }
        String claim = "notice:" + kind + ":" + period;
        if (!data.sends().claim(claim, drive.now())) return TaskResult.outcome("already_sent");
        try {
            mailer.get().send(new Mailer.Mail(w.sender(), w.owner(), message.getKey(), message.getValue(), Map.of()));
        } catch (Channel.PublishFailed e) {
            data.sends().release(claim); // refused: nothing went out, so the next run may send it
            audit(ctx, data, AuditLog.Kind.REFUSED, message.getKey(), e.getMessage());
            return TaskResult.rejected(e.getMessage());
        }
        audit(ctx, data, AuditLog.Kind.NOTICE_SENT, message.getKey(), "sent to the owner");
        return TaskResult.ok();
    }

    private void audit(TaskContext ctx, WorkspaceData data, AuditLog.Kind kind, String subject, String receipt) {
        data.audit().append(new AuditLog.Entry(drive.now().toString(), runId(ctx), kind, "owner", "code", "", subject, AuditLog.sha256(subject), drive.policies(), receipt));
    }
}
