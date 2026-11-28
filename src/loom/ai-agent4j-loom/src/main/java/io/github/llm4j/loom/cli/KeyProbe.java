package io.github.llm4j.loom.cli;

import java.io.IOException;
import java.net.URI;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * {@code weave keys --probe}: asks each provider, with one request that costs nothing (the list of
 * models), whether it accepts the key that is set. A key is sent only to its own provider's fixed
 * address, and its value is never shown: only accepted, rejected (with the status) or unreachable.
 */
final class KeyProbe {

    /** One provider's free, authenticated request. */
    record Endpoint(String url, String header, String prefix, Map<String, String> extra) {}

    /** What the provider said. */
    enum Verdict {
        ACCEPTED,
        REJECTED,
        OTHER,
        UNREACHABLE,
        NOT_PROBED
    }

    /** The answer for one key, in words for the table. */
    record Answer(Verdict verdict, String words) {}

    /** Sends a GET and returns its status; injected so tests reach no network. */
    @FunctionalInterface
    interface Http {
        int get(String url, Map<String, String> headers) throws IOException, InterruptedException;
    }

    private static final Duration TIMEOUT = Duration.ofSeconds(10);

    /** The keys that can be probed for free, by the environment variable that holds them. */
    static final Map<String, Endpoint> ENDPOINTS;

    static {
        Map<String, Endpoint> m = new LinkedHashMap<>();
        m.put("OPENAI_API_KEY", new Endpoint("https://api.openai.com/v1/models", "Authorization", "Bearer ", Map.of()));
        m.put("ANTHROPIC_API_KEY", new Endpoint("https://api.anthropic.com/v1/models", "x-api-key", "", Map.of("anthropic-version", "2023-06-01")));
        m.put("XAI_API_KEY", new Endpoint("https://api.x.ai/v1/models", "Authorization", "Bearer ", Map.of()));
        m.put("GEMINI_API_KEY", new Endpoint("https://generativelanguage.googleapis.com/v1beta/models", "x-goog-api-key", "", Map.of()));
        m.put("GOOGLE_API_KEY", new Endpoint("https://generativelanguage.googleapis.com/v1beta/models", "x-goog-api-key", "", Map.of()));
        ENDPOINTS = Map.copyOf(m);
    }

    private final Http http;

    KeyProbe(Http http) {
        this.http = Objects.requireNonNull(http, "http");
    }

    /**
     * A probe through llm4j's guarded HTTP layer: each request may reach only its provider's fixed
     * host, over HTTPS, with a timeout and a small cap on the reply (only its status is read).
     */
    static KeyProbe system() {
        return new KeyProbe((url, headers) -> {
            String host = URI.create(url).getHost();
            io.github.llm4j.tools.HttpSupport http = io.github.llm4j.tools.HttpSupport.forHosts(TIMEOUT, 64 * 1024, host);
            try {
                return http.get(url, headers).status();
            } catch (io.github.llm4j.tools.ToolRefusal e) {
                throw new IOException(e.getMessage(), e);
            }
        });
    }

    /**
     * Whether the provider accepts the key {@code key} names (held in the variable {@code
     * variable}). The key is resolved for the provider's host only, just before the request.
     */
    Answer probe(String variable, io.github.llm4j.secret.SecretRef key) {
        Optional<Endpoint> e = Optional.ofNullable(ENDPOINTS.get(variable));
        if (e.isEmpty()) return new Answer(Verdict.NOT_PROBED, "not probed: this provider has no free request to ask with");
        Endpoint end = e.get();
        String host = URI.create(end.url()).getHost();
        String value;
        try {
            value = key.resolveFor(host);
        } catch (io.github.llm4j.secret.SecretException notThere) {
            value = null;
        }
        if (value == null || value.isBlank()) return new Answer(Verdict.NOT_PROBED, "not probed: not set");
        Map<String, String> headers = new LinkedHashMap<>(end.extra());
        headers.put(end.header(), end.prefix() + value.strip());
        int status;
        try {
            status = http.get(end.url(), headers);
        } catch (IOException ex) {
            return new Answer(Verdict.UNREACHABLE, "unreachable: " + host + " did not answer (" + ex.getClass().getSimpleName() + ")");
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            return new Answer(Verdict.UNREACHABLE, "unreachable: interrupted");
        }
        if (status >= 200 && status < 300) return new Answer(Verdict.ACCEPTED, "accepted by " + host);
        if (status == 401 || status == 403)
            return new Answer(Verdict.REJECTED, "REJECTED by " + host + " (" + status + "): the key is wrong, expired or revoked; make a new one");
        return new Answer(Verdict.OTHER, host + " answered " + status + ": not known whether the key is good");
    }
}
