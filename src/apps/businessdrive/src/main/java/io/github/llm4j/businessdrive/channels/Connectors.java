package io.github.llm4j.businessdrive.channels;

import io.github.llm4j.businessdrive.sources.SourceReader;
import io.github.llm4j.businessdrive.workspace.Workspace;
import java.util.Optional;

/**
 * How BusinessDrive reaches the outside world for a workspace: its channels, its email provider and
 * its sources. {@link LiveConnectors} uses the real APIs; an offline run and the tests use fakes.
 */
public interface Connectors {

    /** Whether {@code channel} of {@code workspace} can be published to now (its credential is set). */
    boolean connected(Workspace workspace, String channel);

    /** The channel {@code name} of {@code workspace}; call only when {@link #connected} said yes. */
    Channel channel(Workspace workspace, String name);

    /** The workspace's email provider, when it has one and its credential is set. */
    Optional<Mailer> mailer(Workspace workspace);

    /** Reads the workspace's sources. */
    SourceReader sources();
}
