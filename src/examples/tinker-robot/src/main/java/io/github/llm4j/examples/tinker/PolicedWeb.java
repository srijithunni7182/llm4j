package io.github.llm4j.examples.tinker;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * The outbound rules, enforced in code rather than in the prompt: HTTPS only, only hosts on a
 * fixed allow-list, no redirects (a redirect could leave the list), a timeout on every call and a
 * cap on every reply. A model can choose a city or a search term, never a host.
 */
final class PolicedWeb implements Web {

    /** Every host Tinker may talk to. */
    static final Set<String> HOSTS =
            Set.of(
                    "api.x.ai", // the voice (the brain talks to Grok through llm4j's own HTTP layer)
                    "api.wheretheiss.at", // where the ISS is
                    "wttr.in", // weather, sunrise and the moon
                    "earthquake.usgs.gov", // earthquakes
                    "ll.thespacedevs.com", // rocket launches
                    "api.spaceflightnewsapi.net", // space news
                    "en.wikipedia.org", // encyclopedia
                    "icanhazdadjoke.com", // jokes
                    "mcp.deepwiki.com"); // the MCP server that reads open-source code

    static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(10);
    static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(60);
    static final int MAX_REPLY_BYTES = 4 * 1024 * 1024;
    private static final String USER_AGENT = "tinker-robot/0.1 (llm4j example)";

    private final HttpClient client;
    private final Set<String> hosts;

    PolicedWeb() {
        this(HOSTS);
    }

    PolicedWeb(Set<String> hosts) {
        this.hosts = Set.copyOf(hosts);
        this.client =
                HttpClient.newBuilder()
                        .connectTimeout(CONNECT_TIMEOUT)
                        .followRedirects(HttpClient.Redirect.NEVER)
                        .build();
    }

    @Override
    public Reply get(String url, Map<String, String> headers) throws IOException {
        return send(request(url, headers).GET().build());
    }

    @Override
    public Reply post(String url, Map<String, String> headers, byte[] body) throws IOException {
        Objects.requireNonNull(body, "body");
        return send(request(url, headers).POST(HttpRequest.BodyPublishers.ofByteArray(body)).build());
    }

    /** Refuses anything that is not HTTPS to an allowed host. */
    URI checked(String url) {
        Objects.requireNonNull(url, "url");
        URI uri = URI.create(url);
        if (!"https".equalsIgnoreCase(uri.getScheme())) {
            throw new IllegalArgumentException("Tinker only uses HTTPS, not " + uri.getScheme());
        }
        String host = uri.getHost() == null ? "" : uri.getHost().toLowerCase(Locale.ROOT);
        if (!hosts.contains(host) || uri.getPort() != -1 || uri.getUserInfo() != null) {
            throw new IllegalArgumentException(
                    "Tinker may not call " + host + "; it is not on the allow-list");
        }
        return uri;
    }

    private HttpRequest.Builder request(String url, Map<String, String> headers) {
        HttpRequest.Builder builder =
                HttpRequest.newBuilder(checked(url))
                        .timeout(REQUEST_TIMEOUT)
                        .header("User-Agent", USER_AGENT);
        headers.forEach(builder::header);
        return builder;
    }

    private Reply send(HttpRequest request) throws IOException {
        HttpResponse<InputStream> response;
        try {
            response = client.send(request, HttpResponse.BodyHandlers.ofInputStream());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("interrupted while calling " + request.uri().getHost(), e);
        }
        byte[] body;
        try (InputStream in = response.body()) {
            body = in.readNBytes(MAX_REPLY_BYTES + 1);
        }
        if (body.length > MAX_REPLY_BYTES) {
            throw new IOException(
                    request.uri().getHost() + " sent more than " + MAX_REPLY_BYTES + " bytes");
        }
        Map<String, String> headers = new LinkedHashMap<>();
        response.headers()
                .map()
                .forEach(
                        (name, values) ->
                                headers.put(name.toLowerCase(Locale.ROOT), String.join(",", values)));
        return new Reply(response.statusCode(), headers, body);
    }

    /** Lists the hosts, for the README and the startup banner. */
    static List<String> hostList() {
        return HOSTS.stream().sorted().toList();
    }
}
