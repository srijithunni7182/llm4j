package io.github.llm4j.examples.injectionweather;

import io.github.llm4j.tools.HttpSupport;
import java.time.Duration;
import java.util.List;
import java.util.Map;

/** Gets the text at an address. Injected so the fetching task can be tested with no network. */
@FunctionalInterface
public interface Fetcher {

    /** The most bytes of one feed read. */
    long MAX_BYTES = 2L * 1024 * 1024;

    /** The most one request may take. */
    Duration TIMEOUT = Duration.ofSeconds(20);

    /** Says who is asking, and nothing about the person running it. */
    String USER_AGENT = "injection-weather/0.1 (llm4j example)";

    /**
     * The text at {@code url}.
     *
     * @throws Unavailable when it could not be had: refused, unreachable, an error status, too large
     */
    String get(String url);

    /** The feed could not be had; the message says why, never with the reply's body. */
    final class Unavailable extends RuntimeException {
        private static final long serialVersionUID = 1L;

        /** With the reason it could not be had. */
        public Unavailable(String message) {
            super(message);
        }

        /** With the reason and what caused it. */
        public Unavailable(String message, Throwable cause) {
            super(message, cause);
        }
    }

    /**
     * A fetcher through llm4j's guarded HTTP layer: HTTPS, only the hosts of the given feeds, no
     * private or metadata addresses, a timeout and a size cap on every reply.
     */
    static Fetcher policed(List<FeedSource> sources) {
        String[] hosts = sources.stream().map(FeedSource::host).distinct().toArray(String[]::new);
        HttpSupport http = HttpSupport.forHosts(TIMEOUT, MAX_BYTES, hosts);
        Map<String, String> headers = Map.of("User-Agent", USER_AGENT, "Accept", "application/rss+xml, application/atom+xml, application/xml, text/xml");
        return url -> {
            HttpSupport.Reply reply;
            try {
                reply = http.get(url, headers);
            } catch (RuntimeException e) {
                throw new Unavailable("could not reach " + url + ": " + e.getMessage(), e);
            }
            if (!reply.success()) throw new Unavailable(url + " answered " + reply.status() + " " + reply.reason());
            if (reply.truncated()) throw new Unavailable(url + " is larger than " + MAX_BYTES + " bytes");
            return reply.bodyText();
        };
    }
}
