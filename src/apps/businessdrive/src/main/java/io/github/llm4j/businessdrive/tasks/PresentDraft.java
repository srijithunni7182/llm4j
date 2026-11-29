package io.github.llm4j.businessdrive.tasks;

import io.github.llm4j.agent.task.TaskContext;
import io.github.llm4j.agent.task.TaskEffect;
import io.github.llm4j.agent.task.TaskResult;
import io.github.llm4j.businessdrive.Drive;
import io.github.llm4j.businessdrive.channels.Mailer;
import io.github.llm4j.businessdrive.store.DraftBook;
import io.github.llm4j.businessdrive.store.FeatureCatalog;
import io.github.llm4j.businessdrive.store.TrustLedger;
import io.github.llm4j.businessdrive.store.WorkspaceData;
import io.github.llm4j.businessdrive.workspace.Workspace;
import java.util.Set;

/**
 * Puts a checked draft up for a person, just before the step that asks them, with what the step's
 * own arguments can't show (Loom hands the host those, unmasked, through {@code LoomHost.payload}):
 * an email as it will really arrive, with the subject, footer and unsubscribe line code adds; the
 * evidence its feature rests on; how the policy check ended; and the channel's trust. It sends nothing.
 */
public final class PresentDraft extends DriveTask {

    /** The name the script uses. */
    public static final String NAME = "PresentDraft";

    private static final Set<String> KINDS = Set.of("post", "newsletter", "outreach");

    /** For weave: a demo drive of its own. */
    public PresentDraft() {}

    /** Records in {@code drive}'s workspaces. */
    public PresentDraft(Drive drive) {
        super(drive);
    }

    @Override
    public String getName() {
        return NAME;
    }

    @Override
    public String getDescription() {
        return "Records the exact draft a person is about to approve, with its evidence and checks.";
    }

    /** It writes BusinessDrive's own draft book and sends nothing, so it is not an exit. */
    @Override
    public TaskEffect effect() {
        return TaskEffect.READS;
    }

    @Override
    public boolean returnsOutsideContent() {
        return false;
    }

    @Override
    public TaskResult run(TaskContext ctx) {
        Workspace w = workspace(ctx);
        WorkspaceData data = data(ctx);
        String kind = ctx.requireArg("kind", String.class);
        if (!KINDS.contains(kind)) throw new IllegalArgumentException("kind is post, newsletter or outreach, not " + kind);
        String channel = ctx.requireArg("channel", String.class);
        String text = text(ctx, "text").strip();
        String feature = String.valueOf(ctx.arg("feature") == null ? "" : ctx.arg("feature"));
        String link = String.valueOf(ctx.arg("link") == null ? "" : ctx.arg("link"));
        String checked = String.valueOf(ctx.arg("checked") == null ? "none" : ctx.arg("checked"));

        String title;
        String to = "";
        String exact = text;
        switch (kind) {
            case "post" -> title = firstLine(text);
            case "newsletter" -> {
                Emails.Draft d = Emails.split(text);
                title = d.subject();
                int count = data.contacts().mailable().size();
                to = count + " opted-in contacts";
                exact = "Subject: " + d.subject() + "\n\n" + Emails.mail(w, drive.signer(), "{each contact}", d,
                        "You get this because you signed up ({where they signed up}).").text()
                        .replace(Emails.unsubscribeUrl(w, drive.signer(), "{each contact}"), "{their own unsubscribe link}");
            }
            default -> {
                to = ctx.requireArg("to", String.class);
                String organisation = ctx.requireArg("organisation", String.class);
                title = "First email to " + organisation;
                Mailer.Mail mail = Emails.mail(w, drive.signer(), to, new Emails.Draft(SendOutreach.subject(w, organisation), text), SendOutreach.WHY);
                exact = "To: " + to + "\nSubject: " + mail.subject() + "\n\n" + mail.text();
            }
        }

        String evidence = "";
        String source = "";
        if (!feature.isBlank()) {
            try {
                var f = data.catalog().find(FeatureCatalog.keyOf(feature));
                if (f.isPresent()) {
                    evidence = f.get().evidence();
                    source = f.get().source();
                }
            } catch (IllegalArgumentException e) {
                evidence = "";
            }
        }
        String trust;
        String note;
        int streak = 0;
        if (kind.equals("post")) {
            TrustLedger.Standing s = data.trust().standing(channel);
            boolean ceiling = w.channel(channel).map(c -> c.ceiling() == Workspace.Ceiling.ACTS).orElse(false);
            streak = s.streak();
            trust = ceiling ? s.streak() + " of " + TrustLedger.PROMOTE_AFTER : "always asks";
            note = data.trust().next(channel, ceiling).reason() + ". Declining resets the streak to 0.";
        } else {
            trust = "always asks";
            note = kind.equals("newsletter") ? "Compliance approves every newsletter." : "Every first email is approved one at a time, and never in bulk.";
        }
        data.drafts().put(new DraftBook.Draft(drive.now().toString(), runId(ctx), kind, channel, title, exact, to, feature, evidence, source,
                link, drive.policies(), checked, streak, trust, note));
        return TaskResult.ok();
    }

    private static String firstLine(String text) {
        String line = text.strip().split("\n", 2)[0].replaceFirst("^#\\s*", "");
        return line.length() > 90 ? line.substring(0, 87) + "…" : line;
    }
}
