package io.github.llm4j.tools;

import io.github.llm4j.agent.tool.EffectContext;
import io.github.llm4j.mcp.McpHttpPoster;
import java.io.IOException;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import okhttp3.HttpUrl;
import okhttp3.MediaType;
import okhttp3.Request;
import okhttp3.RequestBody;

/**
 * Sends a remote MCP server's POSTs through the policed HTTP layer, for {@link
 * io.github.llm4j.mcp.McpHttpTransport}. The server's own host is the only one reached: HTTPS, or
 * plain HTTP to {@code localhost} for a server on this machine. A private or cloud-metadata address
 * behind any other name is refused, every request has a timeout, and a reply larger than the cap is
 * refused rather than handed on half read.
 *
 * <pre>{@code
 * String url = "https://mcp.deepwiki.com/mcp";
 * McpClient client = new McpClient(
 *         new McpHttpTransport(url, PolicedMcpPoster.forServer(url, Duration.ofSeconds(30)), null));
 * client.initialize();
 * }</pre>
 */
public final class PolicedMcpPoster implements McpHttpPoster {

    /** The largest reply accepted by default. */
    public static final long DEFAULT_MAX_REPLY_BYTES = 8L * 1024 * 1024;

    private static final MediaType JSON = MediaType.get("application/json");

    private final HttpSupport http;
    private final long maxBytes;

    /**
     * A poster for the server at {@code url}.
     *
     * @param url the server's address; its host is the only one this poster reaches
     * @param timeout the most one request may take
     * @param context where the request is audited and traced ({@link EffectContext#noop()} for
     *     nowhere)
     * @param maxBytes the largest reply accepted
     * @throws IllegalArgumentException if {@code url} is not a valid address
     */
    public PolicedMcpPoster(String url, Duration timeout, EffectContext context, long maxBytes) {
        HttpUrl parsed = url == null ? null : HttpUrl.parse(url);
        if (parsed == null) throw new IllegalArgumentException(url + " is not a valid address");
        Objects.requireNonNull(timeout, "timeout");
        Objects.requireNonNull(context, "context");
        String host = parsed.host();
        this.maxBytes = maxBytes;
        this.http =
                new HttpSupport(
                        new NetPolicy(
                                new NetPolicy.Rules(false, false, Set.of(host), false),
                                NetPolicy.Resolver.SYSTEM,
                                host),
                        context,
                        timeout,
                        maxBytes,
                        0);
    }

    /**
     * A poster for the server at {@code url}, auditing nowhere and accepting replies up to {@link
     * #DEFAULT_MAX_REPLY_BYTES}.
     *
     * @param url the server's address
     * @param timeout the most one request may take
     * @return the poster
     */
    public static PolicedMcpPoster forServer(String url, Duration timeout) {
        return new PolicedMcpPoster(url, timeout, EffectContext.noop(), DEFAULT_MAX_REPLY_BYTES);
    }

    /**
     * Posts once; an MCP request is never repeated here, since it may already have been acted on.
     *
     * @throws IOException when the policy refuses the address, the server can't be reached, or the
     *     reply is larger than the cap
     */
    @Override
    public Reply post(String url, Map<String, String> headers, byte[] body) throws IOException {
        Request.Builder request = new Request.Builder().url(url).post(RequestBody.create(body, JSON));
        headers.forEach(request::header);
        HttpSupport.Reply reply;
        try {
            reply = http.send(request.build(), HttpSupport.Retry.NONE);
        } catch (ToolRefusal refused) { // also an UnknownOutcomeException: never repeated here
            throw new IOException(refused.getMessage(), refused);
        }
        if (reply.truncated()) {
            throw new IOException(
                    "the MCP server's reply was larger than " + maxBytes + " bytes");
        }
        Map<String, String> out = new LinkedHashMap<>();
        reply.headers().names().forEach(n -> out.put(n.toLowerCase(Locale.ROOT), reply.headers().get(n)));
        return new Reply(reply.status(), out, reply.body());
    }
}
