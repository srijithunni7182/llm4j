package io.github.llm4j.businessdrive.tasks;

import io.github.llm4j.agent.task.TaskContext;
import io.github.llm4j.agent.task.TaskResult;
import io.github.llm4j.agent.tool.EffectPolicy;
import io.github.llm4j.businessdrive.Drive;
import io.github.llm4j.businessdrive.channels.Channel;
import io.github.llm4j.businessdrive.store.AuditLog;
import io.github.llm4j.businessdrive.store.WorkspaceData;
import io.github.llm4j.businessdrive.workspace.Workspace;
import java.util.Set;

/**
 * Sends one approved first email to a prospect, once. It checks again, at the moment of sending,
 * everything {@link ProspectCheck} checked (an unsubscribe or another run may have come in while the
 * approval waited), claims the address in the send log, and adds the footer and the opt-out link.
 */
public final class SendOutreach extends DriveTask {

    /** The name the script uses. */
    public static final String NAME = "SendOutreach";

    /** The subject every first email carries: plain about what it is. */
    static final String SUBJECT_PREFIX = "A note from ";

    /** Why the reader gets a first email, as its footer says. */
    static final String WHY = "You get this one email because your organisation publishes this address for enquiries. We will not write again unless you reply.";

    /** The subject of a first email to {@code organisation}. */
    static String subject(Workspace w, String organisation) {
        String subject = (SUBJECT_PREFIX + w.name() + " for " + organisation).replaceAll("[\\r\\n]+", " ");
        return subject.length() > Emails.MAX_SUBJECT ? subject.substring(0, Emails.MAX_SUBJECT) : subject;
    }

    /** For weave: a demo drive of its own. */
    public SendOutreach() {}

    /** Sends through {@code drive}'s connectors. */
    public SendOutreach(Drive drive) {
        super(drive);
    }

    @Override
    public String getName() {
        return NAME;
    }

    @Override
    public String getDescription() {
        return "Sends one approved first email to a prospect, once, with an opt-out link.";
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
        String to = ctx.requireArg("to", String.class);
        String organisation = ctx.requireArg("organisation", String.class);
        String text = text(ctx, "text").strip();
        String link = ctx.requireArg("link", String.class);
        String refusal = null;
        if (data.frozen()) refusal = "the workspace is frozen: nothing is sent until an admin unfreezes it";
        else if (drive.connectors().mailer(w).isEmpty()) refusal = "no email provider is connected";
        else if (!text.contains(link)) refusal = "the email does not carry its tracked link";
        else if (data.contacts().isSuppressed(to)) refusal = "the address is suppressed";
        else if (!data.sends().claim(claimOf(to), drive.now()))
            refusal = "the address has been written to before";
        if (refusal != null) {
            audit(ctx, data, AuditLog.Kind.REFUSED, organisation, text, refusal);
            return TaskResult.rejected(refusal);
        }
        try {
            drive.connectors().mailer(w).orElseThrow().send(Emails.mail(w, drive.signer(), to, new Emails.Draft(subject(w, organisation), text), WHY));
        } catch (Channel.PublishFailed e) {
            data.sends().release(claimOf(to)); // refused: nothing went out, so they may be written to later
            audit(ctx, data, AuditLog.Kind.REFUSED, organisation, text, e.getMessage());
            return TaskResult.rejected(e.getMessage());
        }
        audit(ctx, data, AuditLog.Kind.OUTREACH_SENT, organisation, text, "sent to " + organisation);
        return TaskResult.value("sent");
    }

    private static String claimOf(String to) {
        return "outreach:" + io.github.llm4j.businessdrive.store.ContactBook.normalise(to);
    }

    private void audit(TaskContext ctx, WorkspaceData data, AuditLog.Kind kind, String organisation, String text, String receipt) {
        data.audit().append(new AuditLog.Entry(drive.now().toString(), runId(ctx), kind, "outreach", "person", organisation, text, AuditLog.sha256(text), drive.policies(), receipt));
    }
}
