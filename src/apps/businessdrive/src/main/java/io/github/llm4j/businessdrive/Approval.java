package io.github.llm4j.businessdrive;

import io.github.llm4j.businessdrive.workspace.Workspace.Role;
import java.util.Locale;

/**
 * A question a run is waiting on: publish this post, send this newsletter, send this first email.
 * Who may answer depends on what it sends: a post needs a brand approver; anything emailed needs
 * compliance.
 *
 * @param prompt the exact question the run asked, with the exact text that will be sent
 */
public record Approval(String runId, String stepId, String workspace, String workflow, Kind kind, String prompt, String asked) {

    /** What an approval lets go out. */
    public enum Kind {
        POST(Role.BRAND_APPROVER),
        NEWSLETTER(Role.COMPLIANCE),
        OUTREACH(Role.COMPLIANCE),
        OTHER(Role.ADMIN);

        private final Role role;

        Kind(Role role) {
            this.role = role;
        }

        /** The role a person needs to answer it. */
        public Role role() {
            return role;
        }

        /** The kind of a question, from its heading as the script writes it. */
        public static Kind of(String prompt) {
            String p = prompt == null ? "" : prompt.toLowerCase(Locale.ROOT);
            if (p.startsWith("publish this post")) return POST;
            if (p.startsWith("send this newsletter")) return NEWSLETTER;
            if (p.startsWith("send this first email")) return OUTREACH;
            return OTHER;
        }
    }
}
