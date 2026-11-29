package io.github.llm4j.businessdrive.tasks;

import io.github.llm4j.agent.task.TaskContext;
import io.github.llm4j.agent.task.TaskEffect;
import io.github.llm4j.agent.task.TaskResult;
import io.github.llm4j.businessdrive.Drive;
import io.github.llm4j.businessdrive.store.LinkBook;
import io.github.llm4j.businessdrive.store.WorkspaceData;
import io.github.llm4j.businessdrive.workspace.Workspace;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.Set;

/**
 * Whether a newsletter goes out in this run, and to how many: {@code ok} with the number of
 * contacts who confirmed their consent and are not suppressed, or {@code none} with why (no email
 * provider, nobody to send to, the workspace is frozen, or the last newsletter was less than {@link
 * #CADENCE} ago). It never hands a model an address.
 */
public final class SelectAudience extends DriveTask {

    /** The name the script uses. */
    public static final String NAME = "SelectAudience";

    /** The least time between two newsletters. */
    public static final Duration CADENCE = Duration.ofDays(7);

    /** For weave: a demo drive of its own. */
    public SelectAudience() {}

    /** Selects in {@code drive}'s workspaces. */
    public SelectAudience(Drive drive) {
        super(drive);
    }

    @Override
    public String getName() {
        return NAME;
    }

    @Override
    public String getDescription() {
        return "Counts the opted-in contacts a newsletter may go to, and makes its tracked link.";
    }

    @Override
    public TaskEffect effect() {
        return TaskEffect.CHANGES;
    }

    @Override
    public boolean returnsOutsideContent() {
        return false;
    }

    @Override
    public Set<String> okOutcomes() {
        return Set.of("ok", "none");
    }

    @Override
    public TaskResult run(TaskContext ctx) {
        Workspace w = workspace(ctx);
        WorkspaceData data = data(ctx);
        if (data.frozen()) return none("the workspace is frozen");
        if (drive.connectors().mailer(w).isEmpty()) return none("no email provider is connected");
        int count = data.contacts().mailable().size();
        if (count == 0) return none("no contact has confirmed their consent");
        Optional<Instant> last = data.sends().latest("newsletter-run:");
        if (last.isPresent() && last.get().isAfter(drive.now().minus(CADENCE)))
            return none("the last newsletter went out " + last.get() + ", less than " + CADENCE.toDays() + " days ago");
        LinkBook.Link link = data.links().create("email", PlanPosts.featureName(ctx.arg("feature") == null ? "newsletter" : ctx.arg("feature")), drive.now());
        return TaskResult.ok().with("count", count).with("link", PlanPosts.linkUrl(w, link));
    }

    private static TaskResult none(String why) {
        return TaskResult.outcome("none").reason(why);
    }
}
