package io.github.llm4j.businessdrive.offline;

import io.github.llm4j.businessdrive.channels.Channel;
import io.github.llm4j.businessdrive.channels.Connectors;
import io.github.llm4j.businessdrive.channels.Mailer;
import io.github.llm4j.businessdrive.net.Web;
import io.github.llm4j.secret.InMemorySecretStore;
import io.github.llm4j.businessdrive.sources.SourceReader;
import io.github.llm4j.businessdrive.workspace.Workspace;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;

/**
 * Connectors that reach nothing: every configured channel is connected and keeps what it is sent,
 * the mailer keeps every message, and the sources are read through the {@link Web} given (a canned
 * site offline). For offline runs and tests. Thread-safe.
 */
public final class RecordingConnectors implements Connectors {

    /** A post a channel was asked to publish. */
    public record Post(String channel, String text) {}

    private final List<Post> posts = new ArrayList<>();
    private final List<Mailer.Mail> mail = new ArrayList<>();
    private final SourceReader sources;
    private volatile Function<String, RuntimeException> failure = channel -> null;

    /** Reads sources through {@code web}. */
    public RecordingConnectors(Web web) {
        this.sources = new SourceReader(kind -> web, new InMemorySecretStore());
    }

    /** Makes every publish and send on {@code channel} ({@code email} for the mailer) throw what {@code failure} gives. */
    public void failWith(Function<String, RuntimeException> failure) {
        this.failure = failure;
    }

    /** Every post, oldest first. */
    public synchronized List<Post> posts() {
        return List.copyOf(posts);
    }

    /** Every message, oldest first. */
    public synchronized List<Mailer.Mail> mail() {
        return List.copyOf(mail);
    }

    @Override
    public boolean connected(Workspace workspace, String channel) {
        return workspace.channel(channel).isPresent();
    }

    @Override
    public Channel channel(Workspace workspace, String name) {
        int limit = switch (name) {
            case "x" -> 280;
            case "facebook" -> 1500;
            case "blog" -> 8000;
            default -> 2800;
        };
        return new Channel() {
            @Override
            public String name() {
                return name;
            }

            @Override
            public int limit() {
                return limit;
            }

            @Override
            public String format() {
                return "a " + name + " post";
            }

            @Override
            public Receipt publish(String text) {
                RuntimeException e = failure.apply(name);
                if (e != null) throw e;
                synchronized (RecordingConnectors.this) {
                    posts.add(new Post(name, text));
                    return new Receipt(name + "-" + posts.size(), "https://example.com/" + name + "/" + posts.size());
                }
            }
        };
    }

    @Override
    public Optional<Mailer> mailer(Workspace workspace) {
        if (workspace.mailSecret().isEmpty()) return Optional.empty();
        return Optional.of(m -> {
            RuntimeException e = failure.apply("email");
            if (e != null) throw e;
            synchronized (RecordingConnectors.this) {
                mail.add(m);
            }
        });
    }

    @Override
    public SourceReader sources() {
        return sources;
    }

    /** A {@link Web} that answers GETs from {@code pages} (by address) and refuses everything else. */
    public static Web cannedWeb(Map<String, String> pages) {
        return new Web() {
            @Override
            public Response get(String url, Map<String, String> headers) {
                String page = pages.get(url);
                return page == null ? new Response(404, "") : new Response(200, page);
            }

            @Override
            public Response post(String url, Map<String, String> headers, String contentType, String body) {
                return new Response(405, "");
            }
        };
    }
}
