package io.github.llm4j.businessdrive;

import io.github.llm4j.businessdrive.channels.Connectors;
import io.github.llm4j.businessdrive.store.WorkspaceData;
import io.github.llm4j.businessdrive.workspace.Workspace;
import io.github.llm4j.businessdrive.workspace.Workspaces;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.YearMonth;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;

/**
 * What every BusinessDrive task works with: the workspaces, each one's data, the connectors to the
 * outside world, the clock and the fingerprint of the policies the script checks text against. One
 * is made when the application starts and handed to every task.
 */
public final class Drive {

    private final Workspaces workspaces;
    private final Path dataDir;
    private final Connectors connectors;
    private final Clock clock;
    private final String policies;
    private final Signer signer;
    private volatile boolean priced;
    private final Map<String, WorkspaceData> data = new ConcurrentHashMap<>();

    /**
     * @param dataDir where each workspace's data is kept, or null to keep it in memory
     * @param policies the fingerprint of the policy files, recorded with every send
     * @param signer signs the tokens in unsubscribe links
     */
    public Drive(Workspaces workspaces, Path dataDir, Connectors connectors, Clock clock, String policies, Signer signer) {
        this.workspaces = Objects.requireNonNull(workspaces, "workspaces");
        this.dataDir = dataDir;
        this.connectors = Objects.requireNonNull(connectors, "connectors");
        this.clock = Objects.requireNonNull(clock, "clock");
        this.policies = Objects.requireNonNull(policies, "policies");
        this.signer = Objects.requireNonNull(signer, "signer");
    }

    /** Whether model calls are priced: false offline, where spend is counted in tokens only. */
    public boolean priced() {
        return priced;
    }

    /** Says whether model calls are priced; the application sets it when it loads a price table. */
    public void priced(boolean priced) {
        this.priced = priced;
    }

    /** Signs and checks unsubscribe tokens. */
    public Signer signer() {
        return signer;
    }

    /** The workspace {@code id}; an unknown id is refused. */
    public Workspace workspace(String id) {
        return workspaces.require(id);
    }

    /** Every workspace. */
    public Workspaces workspaces() {
        return workspaces;
    }

    /** The data of the workspace {@code id}. */
    public WorkspaceData data(String id) {
        workspaces.require(id);
        return data.computeIfAbsent(id, k -> new WorkspaceData(dataDir == null ? null : dataDir.resolve(k)));
    }

    public Connectors connectors() {
        return connectors;
    }

    public Instant now() {
        return clock.instant();
    }

    public Clock clock() {
        return clock;
    }

    /** The calendar month credits are counted in (UTC). */
    public YearMonth month() {
        return YearMonth.from(clock.instant().atZone(ZoneOffset.UTC));
    }

    /** The fingerprint of the policies text was checked against. */
    public String policies() {
        return policies;
    }
}
