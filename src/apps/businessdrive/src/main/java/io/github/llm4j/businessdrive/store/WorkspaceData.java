package io.github.llm4j.businessdrive.store;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Objects;

/**
 * Everything BusinessDrive keeps for one workspace, under {@code <dataDir>/<workspace>/}, or in
 * memory when no folder is given. The freeze switch is a file of its own, so it can be set from
 * outside the process as well.
 */
public final class WorkspaceData {

    private final Path dir;
    private final CreditLedger credits;
    private final FeatureCatalog catalog;
    private final TrustLedger trust;
    private final ContactBook contacts;
    private final LinkBook links;
    private final SendLog sends;
    private final AuditLog audit;
    private final DraftBook drafts;
    private volatile boolean frozenInMemory;

    /** The data of one workspace in {@code dir}, or in memory when it is null. */
    public WorkspaceData(Path dir) {
        this.dir = dir;
        this.credits = new CreditLedger(file("credits.json"));
        this.catalog = new FeatureCatalog(file("features.json"));
        this.trust = new TrustLedger(file("trust.json"));
        this.contacts = new ContactBook(file("contacts.json"));
        this.links = new LinkBook(file("links.json"));
        this.sends = new SendLog(file("sends.json"));
        this.audit = new AuditLog(file("audit.jsonl"));
        this.drafts = new DraftBook(file("drafts.json"));
    }

    /** Data kept in memory only, for tests and checks. */
    public static WorkspaceData inMemory() {
        return new WorkspaceData(null);
    }

    public CreditLedger credits() { return credits; }

    public FeatureCatalog catalog() { return catalog; }

    public TrustLedger trust() { return trust; }

    public ContactBook contacts() { return contacts; }

    public LinkBook links() { return links; }

    public SendLog sends() { return sends; }

    public AuditLog audit() { return audit; }

    public DraftBook drafts() { return drafts; }

    /** Whether every send of this workspace is stopped. */
    public boolean frozen() {
        return dir == null ? frozenInMemory : Files.exists(Objects.requireNonNull(file("FROZEN")));
    }

    /** Stops or allows every send of this workspace. */
    public void freeze(boolean on) {
        if (dir == null) {
            frozenInMemory = on;
            return;
        }
        Path flag = file("FROZEN");
        try {
            if (on) {
                Files.createDirectories(dir);
                if (!Files.exists(flag)) Files.writeString(flag, "Every send of this workspace is stopped. Delete this file, or unfreeze it, to allow sends again.\n");
            } else {
                Files.deleteIfExists(flag);
            }
        } catch (IOException e) {
            throw new UncheckedIOException("the freeze switch at " + flag + " could not be " + (on ? "set" : "cleared"), e);
        }
    }

    private Path file(String name) {
        return dir == null ? null : dir.resolve(name);
    }
}
