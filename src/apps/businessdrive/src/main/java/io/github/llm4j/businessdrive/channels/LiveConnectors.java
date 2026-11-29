package io.github.llm4j.businessdrive.channels;

import io.github.llm4j.businessdrive.net.PolicedWeb;
import io.github.llm4j.businessdrive.sources.SourceReader;
import io.github.llm4j.businessdrive.workspace.Workspace;
import io.github.llm4j.businessdrive.workspace.Workspace.ChannelSettings;
import io.github.llm4j.secret.SecretRef;
import io.github.llm4j.secret.SecretStore;
import java.util.Objects;
import java.util.Optional;

/**
 * The real APIs. Each adapter's HTTP reaches only that platform's host, and each credential is
 * read from the secret store by name, per request, and released only to the host it is bound to.
 */
public final class LiveConnectors implements Connectors {

    private final SecretStore secrets;
    private final SourceReader sources;

    /** Reads credentials from {@code secrets}. */
    public LiveConnectors(SecretStore secrets) {
        this.secrets = Objects.requireNonNull(secrets, "secrets");
        this.sources = new SourceReader(kind -> switch (kind) {
            case GITHUB -> PolicedWeb.forHosts("api.github.com");
            case WEBSITE -> PolicedWeb.anyPublicHost();
            case FACEBOOK, INSTAGRAM -> PolicedWeb.forHosts("graph.facebook.com");
        }, secrets);
    }

    @Override
    public boolean connected(Workspace workspace, String channel) {
        return workspace.channel(channel).map(s -> secrets.contains(s.secret())).orElse(false);
    }

    @Override
    public Channel channel(Workspace workspace, String name) {
        ChannelSettings s = workspace.channel(name).orElseThrow(() -> new IllegalArgumentException("workspace " + workspace.id() + " has no channel " + name));
        SecretRef key = SecretRef.of(secrets, s.secret());
        return switch (name) {
            case "linkedin" -> new LinkedInChannel(PolicedWeb.forHosts(LinkedInChannel.HOST), s.target(), () -> key.resolveFor(LinkedInChannel.HOST));
            case "x" -> new XChannel(PolicedWeb.forHosts(XChannel.HOST), () -> key.resolveFor(XChannel.HOST));
            case "facebook" -> new FacebookPageChannel(PolicedWeb.forHosts(FacebookPageChannel.HOST), s.target(), () -> key.resolveFor(FacebookPageChannel.HOST));
            case "blog" -> new DevToChannel(PolicedWeb.forHosts(DevToChannel.HOST), () -> key.resolveFor(DevToChannel.HOST));
            default -> throw new IllegalArgumentException("BusinessDrive does not publish on " + name);
        };
    }

    @Override
    public Optional<Mailer> mailer(Workspace workspace) {
        if (workspace.mailSecret().isEmpty() || !secrets.contains(workspace.mailSecret())) return Optional.empty();
        SecretRef key = SecretRef.of(secrets, workspace.mailSecret());
        return Optional.of(new SendGridMailer(PolicedWeb.forHosts(SendGridMailer.HOST), () -> key.resolveFor(SendGridMailer.HOST)));
    }

    @Override
    public SourceReader sources() {
        return sources;
    }
}
