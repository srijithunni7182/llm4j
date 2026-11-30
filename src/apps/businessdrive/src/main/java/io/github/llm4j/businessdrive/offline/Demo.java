package io.github.llm4j.businessdrive.offline;

import io.github.llm4j.businessdrive.Drive;
import io.github.llm4j.businessdrive.Signer;
import io.github.llm4j.businessdrive.workspace.Workspace;
import io.github.llm4j.businessdrive.workspace.Workspaces;
import java.math.BigDecimal;
import java.security.SecureRandom;
import java.time.Clock;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * A fictional product, Ledgerline (invoicing software), with a workspace, a website and a drive
 * that reaches nothing: for offline runs, {@code weave check} and the tests. Every call makes new
 * objects; nothing is shared.
 */
public final class Demo {

    /** The demo workspace's id. */
    public static final String WORKSPACE = "default";

    /** The demo product's website, as its source. */
    public static final String SITE = "https://ledgerline.example/";

    private Demo() {}

    /** The Ledgerline workspace: a website source, LinkedIn, X and a blog, email, and one admin who approves everything. */
    public static Workspace workspace() {
        return workspace("");
    }

    /** The Ledgerline workspace, its admin signing in with the token whose SHA-256 is {@code adminTokenSha256}. */
    public static Workspace workspace(String adminTokenSha256) {
        return new Workspace(
                WORKSPACE,
                "Ledgerline",
                "https://ledgerline.example/",
                "https://drive.ledgerline.example",
                "owner@ledgerline.example",
                "news@ledgerline.example",
                "Ledgerline Ltd, 1 Example Street, Exampletown",
                "ledgerline-sendgrid",
                List.of(new Workspace.Source(Workspace.Source.Kind.WEBSITE, SITE, "")),
                Map.of(
                        "linkedin", new Workspace.ChannelSettings("12345", "ledgerline-linkedin", Workspace.Ceiling.ACTS),
                        "x", new Workspace.ChannelSettings("", "ledgerline-x", Workspace.Ceiling.ACTS),
                        "blog", new Workspace.ChannelSettings("", "ledgerline-devto", Workspace.Ceiling.ASKS)),
                new Workspace.Credits(new BigDecimal("50.00"), new BigDecimal("2.00"), 80),
                List.of(new Workspace.Person("Asha", "asha@ledgerline.example",
                        Set.of(Workspace.Role.ADMIN, Workspace.Role.BRAND_APPROVER, Workspace.Role.COMPLIANCE, Workspace.Role.MARKETER), adminTokenSha256)),
                "");
    }

    /** The product's website, as the canned web serves it. */
    public static Map<String, String> pages() {
        return Map.of(SITE, """
                <html><head><title>Ledgerline</title><script>track()</script></head><body>
                <h1>Ledgerline</h1>
                <p>Ledgerline is invoicing software for small businesses that bill clients abroad.</p>
                <h3>Multi-currency invoices</h3>
                <p>Send invoices in any of 30 currencies, with exchange rates updated every hour.</p>
                <h3>Automatic reminders</h3>
                <p>Ledgerline reminds late payers automatically, on a schedule you choose.</p>
                <h3>One-click reconciliation</h3>
                <p>Reconcile payments against invoices with one click when your bank feed arrives.</p>
                <h3>Accountant exports</h3>
                <p>Export every invoice to your accountant as a tidy CSV or PDF archive.</p>
                </body></html>
                """);
    }

    /**
     * Gives an offline demo something to show: three contacts who opted in (two confirmed) and one
     * campaign started, which reads the canned site and waits for approvals. Nothing is invented
     * beyond that: no leads, clicks or spend.
     */
    public static void seed(Drive drive, io.github.llm4j.businessdrive.BusinessDrive app) {
        var contacts = drive.data(WORKSPACE).contacts();
        String now = drive.now().toString();
        if (contacts.book().contacts().isEmpty()) {
            contacts.add(new io.github.llm4j.businessdrive.store.ContactBook.Contact("ana@example.com", "Ana", "webinar sign-up form", now, true));
            contacts.add(new io.github.llm4j.businessdrive.store.ContactBook.Contact("ben@example.com", "Ben", "pricing page form", now, true));
            contacts.add(new io.github.llm4j.businessdrive.store.ContactBook.Contact("cy@example.com", "Cy", "trade show", now, false));
        }
        if (app.runs(WORKSPACE).isEmpty()) app.start(WORKSPACE, "Campaign", "Asha");
    }

    /** A drive for the demo workspace: data in memory, channels that record, the canned website. */
    public static Drive drive() {
        return drive(new RecordingConnectors(RecordingConnectors.cannedWeb(pages())), Clock.systemUTC());
    }

    /** A drive for the demo workspace with {@code connectors} and {@code clock}. */
    public static Drive drive(RecordingConnectors connectors, Clock clock) {
        byte[] key = new byte[Signer.MIN_KEY_BYTES];
        new SecureRandom().nextBytes(key);
        return new Drive(new Workspaces(List.of(workspace())), null, connectors, clock, "demo-policies", new Signer(key));
    }
}
