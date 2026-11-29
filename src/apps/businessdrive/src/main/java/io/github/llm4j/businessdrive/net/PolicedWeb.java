package io.github.llm4j.businessdrive.net;

import io.github.llm4j.agent.tool.EffectContext;
import io.github.llm4j.tools.HttpSupport;
import io.github.llm4j.tools.NetPolicy;
import java.time.Duration;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import okhttp3.MediaType;
import okhttp3.Request;
import okhttp3.RequestBody;

/**
 * {@link Web} over llm4j's policed HTTP layer: https only, no redirects followed, never a loopback,
 * private or cloud-metadata address (even when a public name resolves to one), a timeout on every
 * request and a cap on every reply. With hosts named, only those hosts; with none, any public host
 * (for reading pages a prospect search found).
 */
public final class PolicedWeb implements Web {

    /** The most one request may take. */
    public static final Duration TIMEOUT = Duration.ofSeconds(20);

    /** The most of a reply read, in bytes. */
    public static final long MAX_BYTES = 2_000_000;

    private static final int GET_RETRIES = 2;

    private final HttpSupport http;

    private PolicedWeb(HttpSupport http) {
        this.http = http;
    }

    /** Reaches only {@code hosts}. */
    public static PolicedWeb forHosts(String... hosts) {
        return new PolicedWeb(HttpSupport.forHosts(TIMEOUT, MAX_BYTES, hosts));
    }

    /** Reaches any public host over https. */
    public static PolicedWeb anyPublicHost() {
        NetPolicy policy = new NetPolicy(new NetPolicy.Rules(false, false, Set.of(), false), NetPolicy.Resolver.SYSTEM, null);
        return new PolicedWeb(new HttpSupport(policy, EffectContext.noop(), TIMEOUT, MAX_BYTES, GET_RETRIES));
    }

    @Override
    public Response get(String url, Map<String, String> headers) {
        HttpSupport.Reply reply = http.get(url, headers);
        return new Response(reply.status(), reply.bodyText());
    }

    @Override
    public Response post(String url, Map<String, String> headers, String contentType, String body) {
        Objects.requireNonNull(body, "body");
        Request.Builder request = new Request.Builder().url(url).post(RequestBody.create(body, MediaType.get(contentType)));
        headers.forEach(request::header);
        HttpSupport.Reply reply = http.send(request.build(), HttpSupport.Retry.NONE);
        return new Response(reply.status(), reply.bodyText());
    }
}
