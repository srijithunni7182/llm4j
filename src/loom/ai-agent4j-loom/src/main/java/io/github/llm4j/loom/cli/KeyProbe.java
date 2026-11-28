package io.github.llm4j.loom.cli;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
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

    /** A probe over the JDK's HTTP client, through the system proxy, with a timeout. */
    static KeyProbe system() {
        HttpClient client = HttpClient.newBuilder().connectTimeout(TIMEOUT).followRedirects(HttpClient.Redirect.NEVER).build();
        return new KeyProbe((url, headers) -> {
            HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(url)).timeout(TIMEOUT).GET();
            headers.forEach(b::header);
            return client.send(b.build(), HttpResponse.BodyHandlers.discarding()).statusCode();
        });
    }

    /** Whether the provider accepts the key held in {@code variable}. */
    Answer probe(String variable, String value) {
        Optional<Endpoint> e = Optional.ofNullable(ENDPOINTS.get(variable));
        if (e.isEmpty()) return new Answer(Verdict.NOT_PROBED, "not probed: this provider has no free request to ask with");
        if (value == null || value.isBlank()) return new Answer(Verdict.NOT_PROBED, "not probed: not set");
        Endpoint end = e.get();
        Map<String, String> headers = new LinkedHashMap<>(end.extra());
        headers.put(end.header(), end.prefix() + value.strip());
        String host = URI.create(end.url()).getHost();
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
