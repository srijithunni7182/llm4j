package io.github.llm4j.businessdrive;

import java.util.Locale;
import java.util.Optional;

/**
 * The five agents people see, each standing for a group of the workflow's steps. A step's name (an
 * agent, an extractor, an evaluator or a task, as the script names it) belongs to one of them; the
 * console shows what each is doing and what it has spent.
 */
public enum Crew {
    /** Reads the product's sources and finds its features. */
    SCOUT("Reads GitHub, the website and social pages", "ReadSources", "ProductFacts", "PickFeature", "ProductBrief"),
    /** Writes posts, articles, newsletters and first emails. */
    WRITER("Writes stories, articles and emails", "Copywriter", "Editor", "OutreachWriter", "PlanPosts"),
    /** Checks every draft against the policies. */
    CHECKER("Checks every draft against the policies", "Compliance", "ChannelTrust"),
    /** Publishes and sends, with receipts. */
    PUBLISHER("Posts and sends, with receipts", "Publish", "SendCampaign", "SendOutreach", "SelectAudience", "RecordDecline", "PresentDraft", "NotifyOwner"),
    /** Finds organisations and drafts outreach. */
    PROSPECTOR("Finds organisations and drafts outreach", "ProspectScout", "ProspectList", "ProspectCheck"),
    /** Whatever none of the others claims, such as the credit check. */
    DRIVE("The harness itself: credits and reports", "CreditCheck");

    private final String role;
    private final String[] steps;

    Crew(String role, String... steps) {
        this.role = role;
        this.steps = steps;
    }

    /** What it does, in a few words. */
    public String role() {
        return role;
    }

    /** The name the console shows. */
    public String label() {
        return name().toLowerCase(Locale.ROOT);
    }

    /**
     * The member a step belongs to, from a name as the runtime reports it: {@code Copywriter},
     * {@code run Publish}, {@code extract ProductFacts} or {@code evaluator Compliance}.
     */
    public static Optional<Crew> of(String stepName) {
        if (stepName == null) return Optional.empty();
        String name = stepName.strip();
        int space = name.lastIndexOf(' ');
        if (space >= 0) name = name.substring(space + 1);
        for (Crew c : values()) for (String s : c.steps) if (s.equals(name)) return Optional.of(c);
        return Optional.empty();
    }
}
