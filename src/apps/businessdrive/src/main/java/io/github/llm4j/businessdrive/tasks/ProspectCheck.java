package io.github.llm4j.businessdrive.tasks;

import io.github.llm4j.agent.task.TaskContext;
import io.github.llm4j.agent.task.TaskEffect;
import io.github.llm4j.agent.task.TaskResult;
import io.github.llm4j.businessdrive.Drive;
import io.github.llm4j.businessdrive.store.ContactBook;
import io.github.llm4j.businessdrive.store.LinkBook;
import io.github.llm4j.businessdrive.store.WorkspaceData;
import io.github.llm4j.businessdrive.workspace.Workspace;
import java.net.URI;
import java.time.Duration;
import java.util.Locale;
import java.util.Set;

/**
 * Whether a prospect the scout found may be written to. Code checks what the scout was only asked
 * to do: the address is a business address published on the organisation's own website (its domain
 * is the domain of the page it was found on, and not a free-mail provider), it is not suppressed, it
 * is not already an opted-in contact, it has never been written to, and the workspace has not reached
 * {@link #PER_WEEK} first emails this week; and the organisation's name is a plain name (it goes in
 * a subject line). {@code allowed} comes with the address and name as code accepted them, and the
 * email's tracked link.
 */
public final class ProspectCheck extends DriveTask {

    /** The name the script uses. */
    public static final String NAME = "ProspectCheck";

    /** The most first emails to prospects a workspace sends in seven days. */
    public static final int PER_WEEK = 10;

    private static final java.util.regex.Pattern ORGANISATION = java.util.regex.Pattern.compile("[\\p{L}\\p{N}][\\p{L}\\p{N} &.,'()-]{0,79}");
    /**
     * Domains many organisations' pages sit under: an address there is the platform's, not the
     * organisation's. Not a public-suffix list; it names the common ones, and the approver sees the
     * address before anything is sent.
     */
    private static final Set<String> SHARED = Set.of(
            "github.io", "gitlab.io", "wordpress.com", "blogspot.com", "medium.com", "substack.com", "wixsite.com",
            "squarespace.com", "netlify.app", "vercel.app", "herokuapp.com", "pages.dev", "web.app", "firebaseapp.com",
            "notion.site", "carrd.co", "webflow.io", "co.uk", "org.uk", "ac.uk", "com.au", "co.nz", "co.in", "co.jp", "com.br");

    private static final Set<String> FREE_MAIL = Set.of(
            "gmail.com", "googlemail.com", "yahoo.com", "outlook.com", "hotmail.com", "live.com", "icloud.com", "me.com",
            "aol.com", "proton.me", "protonmail.com", "gmx.com", "gmx.de", "mail.com", "yandex.com", "zoho.com", "qq.com", "163.com");

    /** For weave: a demo drive of its own. */
    public ProspectCheck() {}

    /** Checks against {@code drive}'s workspaces. */
    public ProspectCheck(Drive drive) {
        super(drive);
    }

    @Override
    public String getName() {
        return NAME;
    }

    @Override
    public String getDescription() {
        return "Checks a prospect's address in code before anyone writes to them.";
    }

    /**
     * It records a tracked link in BusinessDrive's own book and sends nothing, so it is not an exit:
     * the address and page a model found are its input by design, and it checks them. What it
     * returns ({@code email}, {@code organisation}) is what code accepted, and is all the send may use.
     */
    @Override
    public TaskEffect effect() {
        return TaskEffect.READS;
    }

    @Override
    public boolean returnsOutsideContent() {
        return false;
    }

    @Override
    public Set<String> okOutcomes() {
        return Set.of("allowed", "refused");
    }

    @Override
    public TaskResult run(TaskContext ctx) {
        Workspace w = workspace(ctx);
        WorkspaceData data = data(ctx);
        String organisation = ctx.requireArg("organisation", String.class).strip();
        String refusal = ORGANISATION.matcher(organisation).matches() ? refusal(data, ctx.requireArg("email", String.class), ctx.requireArg("source", String.class))
                : "the organisation's name is not a plain name of at most 80 characters";
        if (refusal != null) return TaskResult.outcome("refused").reason(refusal);
        LinkBook.Link link = data.links().create("outreach", "outreach", drive.now());
        return TaskResult.outcome("allowed").with("link", PlanPosts.linkUrl(w, link))
                .with("email", ContactBook.normalise(ctx.requireArg("email", String.class))).with("organisation", organisation);
    }

    String refusal(WorkspaceData data, String email, String source) {
        String address;
        try {
            address = ContactBook.normalise(email);
        } catch (IllegalArgumentException e) {
            return "not an email address";
        }
        String domain = address.substring(address.indexOf('@') + 1);
        String host;
        try {
            URI uri = URI.create(source.strip());
            if (!"https".equals(uri.getScheme()) || uri.getHost() == null) return "the page it was found on is not an https address";
            host = uri.getHost().toLowerCase(Locale.ROOT);
        } catch (IllegalArgumentException e) {
            return "the page it was found on is not a valid address";
        }
        if (FREE_MAIL.contains(domain)) return "a free-mail address is a personal address";
        if (SHARED.contains(domain)) return "the address is on a hosting platform's or a public domain, not the organisation's own";
        if (!host.equals(domain) && !host.endsWith("." + domain)) return "the address is not on the domain of the page it was found on";
        if (data.contacts().isSuppressed(address)) return "the address is suppressed";
        if (data.contacts().find(address).isPresent()) return "the address is already an opted-in contact";
        if (data.sends().when("outreach:" + address).isPresent()) return "the address has been written to before";
        if (data.sends().countSince("outreach:", drive.now().minus(Duration.ofDays(7))) >= PER_WEEK)
            return "the workspace has sent its " + PER_WEEK + " first emails this week";
        return null;
    }
}
