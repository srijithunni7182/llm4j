package io.github.llm4j.businessdrive.tasks;

import io.github.llm4j.agent.task.TaskContext;
import io.github.llm4j.agent.task.TaskResult;
import io.github.llm4j.agent.tool.EffectPolicy;
import io.github.llm4j.businessdrive.Drive;
import io.github.llm4j.businessdrive.channels.Channel;
import io.github.llm4j.businessdrive.channels.Mailer;
import io.github.llm4j.businessdrive.store.AuditLog;
import io.github.llm4j.businessdrive.store.ContactBook;
import io.github.llm4j.businessdrive.store.FeatureCatalog;
import io.github.llm4j.businessdrive.store.WorkspaceData;
import io.github.llm4j.businessdrive.workspace.Workspace;
import io.github.llm4j.tools.UnknownOutcomeException;
import java.util.List;
import java.util.Set;

/**
 * Sends an approved newsletter to every contact who confirmed their consent and is not suppressed,
 * read again at the moment of sending, so an unsubscribe that came in while the approval waited is
 * honoured. Each contact is claimed in the send log before their copy goes, so a retried or resumed
 * step never emails anyone twice. A copy whose delivery is unknown is counted as such and not sent
 * again. Every message carries the footer and the one-click unsubscribe.
 */
public final class SendCampaign extends DriveTask {

    /** The name the script uses. */
    public static final String NAME = "SendCampaign";

    /** The most copies one newsletter sends. */
    public static final int MAX_RECIPIENTS = 10_000;

    /** For weave: a demo drive of its own. */
    public SendCampaign() {}

    /** Sends through {@code drive}'s connectors. */
    public SendCampaign(Drive drive) {
        super(drive);
    }

    @Override
    public String getName() {
        return NAME;
    }

    @Override
    public String getDescription() {
        return "Sends an approved newsletter to opted-in contacts, each once, with an unsubscribe link.";
    }

    @Override
    public EffectPolicy policy() {
        return new EffectPolicy(EffectPolicy.OnUnknown.SKIP, true, 1);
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
        String text = text(ctx, "text");
        String feature = ctx.requireArg("feature", String.class);
        String link = ctx.requireArg("link", String.class);
        String refusal = null;
        Emails.Draft draft = null;
        if (data.frozen()) refusal = "the workspace is frozen: nothing is sent until an admin unfreezes it";
        else if (drive.connectors().mailer(w).isEmpty()) refusal = "no email provider is connected";
        else {
            try {
                draft = Emails.split(text);
                if (!draft.body().contains(link)) refusal = "the newsletter does not carry its tracked link";
            } catch (IllegalArgumentException e) {
                refusal = e.getMessage();
            }
        }
        if (refusal != null) {
            audit(ctx, data, AuditLog.Kind.REFUSED, text, refusal);
            return TaskResult.rejected(refusal);
        }

        Mailer mailer = drive.connectors().mailer(w).orElseThrow();
        data.sends().claim("newsletter-run:" + ctx.idempotencyKey(), drive.now());
        List<ContactBook.Contact> to = data.contacts().mailable().stream().limit(MAX_RECIPIENTS).toList();
        int sent = 0, already = 0, refused = 0, unknown = 0;
        for (ContactBook.Contact contact : to) {
            String claim = "newsletter:" + ctx.idempotencyKey() + ":" + contact.email();
            if (!data.sends().claim(claim, drive.now())) {
                already++;
                continue;
            }
            try {
                mailer.send(Emails.mail(w, drive.signer(), contact.email(), draft,
                        "You get this because you signed up (" + contact.consentSource() + ")."));
                sent++;
            } catch (Channel.PublishFailed e) {
                data.sends().release(claim); // refused: nothing went out, so a retry of the step may send it
                refused++;
            } catch (UnknownOutcomeException e) {
                unknown++;
            }
        }
        data.catalog().markAnnounced(FeatureCatalog.keyOf(feature), drive.now());
        String summary = sent + " sent, " + already + " already sent by this step, " + refused + " refused by the provider, " + unknown + " may not have been sent";
        audit(ctx, data, AuditLog.Kind.NEWSLETTER_SENT, text, summary);
        return TaskResult.value(summary).with("sent", sent).with("refused", refused).with("unknown", unknown);
    }

    private void audit(TaskContext ctx, WorkspaceData data, AuditLog.Kind kind, String text, String receipt) {
        data.audit().append(new AuditLog.Entry(drive.now().toString(), runId(ctx), kind, "email", "person",
                String.valueOf(ctx.arg("feature")), text, AuditLog.sha256(text), drive.policies(), receipt));
    }
}
