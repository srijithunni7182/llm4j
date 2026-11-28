package io.github.llm4j.tools;

import io.github.llm4j.agent.tool.EffectContext;
import java.io.IOException;
import java.net.ConnectException;
import java.net.InetAddress;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.time.Duration;
import java.time.Instant;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import javax.net.ssl.SSLHandshakeException;
import okhttp3.Dns;
import okhttp3.Headers;
import okhttp3.HttpUrl;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;

/**
 * Sends HTTP requests for tools, under a {@link NetPolicy}: bounded time and size, explicit
 * redirects, and retries that know the difference between "never sent" and "may have been
 * delivered".
 */
public final class HttpSupport {

    /** How much to retry. */
    public enum Retry {
        /** Never. */
        NONE,
        /** Failures that provably sent nothing, and 429/5xx replies: right for a webhook. */
        UNSENT_AND_STATUS,
        /**
         * Also a request that may have been delivered: only for requests that are safe to repeat.
         */
        ALL
    }

    /** A completed exchange. */
    public record Reply(
            int status,
            String reason,
            String contentType,
            byte[] body,
            boolean truncated,
            Headers headers) {
        public String bodyText() {
            return new String(body, java.nio.charset.StandardCharsets.UTF_8);
        }

        public boolean success() {
            return status >= 200 && status < 300;
        }

        public Optional<String> header(String name) {
            return Optional.ofNullable(headers.get(name));
        }
    }

    private static final Duration MAX_RETRY_AFTER = Duration.ofSeconds(30);
    private static final int MAX_REDIRECTS = 3;

    private final OkHttpClient client;
    private final NetPolicy policy;
    private final EffectContext context;
    private final long maxBytes;
    private final int retries;
    private final Duration timeout;
    private final javax.net.ssl.SSLSocketFactory sslSocketFactory;
    private final javax.net.ssl.X509TrustManager trust;

    public HttpSupport(
            NetPolicy policy, EffectContext context, Duration timeout, long maxBytes, int retries) {
        this(policy, context, timeout, maxBytes, retries, null, null);
    }

    /**
     * As above, trusting {@code trust} (and the matching socket factory) instead of the JDK's
     * default certificate authorities: for a service behind a private authority, or a test server
     * with its own. Certificate and host-name checks stay on whatever is passed; there is no way
     * here to turn them off.
     *
     * @param sslSocketFactory made from {@code trust}, or null for the JDK's defaults
     * @param trust the authorities to trust, or null for the JDK's defaults
     */
    public HttpSupport(
            NetPolicy policy,
            EffectContext context,
            Duration timeout,
            long maxBytes,
            int retries,
            javax.net.ssl.SSLSocketFactory sslSocketFactory,
            javax.net.ssl.X509TrustManager trust) {
        this.policy = policy;
        this.context = context;
        this.maxBytes = maxBytes;
        this.retries = retries;
        this.timeout = timeout;
        this.sslSocketFactory = sslSocketFactory;
        this.trust = trust;
        OkHttpClient.Builder builder =
                new OkHttpClient.Builder()
                        .followRedirects(false)
                        .followSslRedirects(false)
                        .retryOnConnectionFailure(false)
                        .connectTimeout(timeout.toMillis(), TimeUnit.MILLISECONDS)
                        .readTimeout(timeout.toMillis(), TimeUnit.MILLISECONDS)
                        .writeTimeout(timeout.toMillis(), TimeUnit.MILLISECONDS)
                        .callTimeout(timeout.toMillis(), TimeUnit.MILLISECONDS);
        if (sslSocketFactory != null && trust != null)
            builder.sslSocketFactory(sslSocketFactory, trust);
        this.client = builder.build();
    }

    /** How often {@link #forHosts} retries a request that is safe to repeat. */
    private static final int FOR_HOSTS_RETRIES = 2;

    /**
     * The policed HTTP layer for a tool of your own, in one line: HTTPS only, to the listed hosts
     * and nowhere else (an entry may be {@code *.example.com}), never to a loopback, private or
     * cloud-metadata address even if a listed name resolves to one, no redirects followed, {@code
     * timeout} on every request and at most {@code maxBytes} of a reply read.
     *
     * <pre>{@code
     * HttpSupport http = HttpSupport.forHosts(Duration.ofSeconds(10), 1_000_000, "api.wheretheiss.at");
     * HttpSupport.Reply reply = http.get("https://api.wheretheiss.at/v1/satellites/25544", Map.of());
     * }</pre>
     *
     * @param timeout the most one request may take
     * @param maxBytes the most bytes of a reply read; a longer one is cut and marked truncated
     * @param hosts the host names this layer may reach: at least one, names not URLs
     * @return the layer
     * @throws IllegalArgumentException for no hosts, a URL or port given as a host, or a limit that
     *     is not positive
     */
    public static HttpSupport forHosts(Duration timeout, long maxBytes, String... hosts) {
        java.util.Objects.requireNonNull(timeout, "timeout");
        if (timeout.isNegative() || timeout.isZero())
            throw new IllegalArgumentException("the timeout must be positive, not " + timeout);
        if (maxBytes <= 0)
            throw new IllegalArgumentException("maxBytes must be positive, not " + maxBytes);
        if (hosts == null || hosts.length == 0)
            throw new IllegalArgumentException(
                    "name at least one host: an empty list would allow every host");
        for (String host : hosts) {
            if (host == null || host.isBlank() || host.contains("/") || host.contains(":"))
                throw new IllegalArgumentException(
                        "each entry must be a host name such as api.example.com, not '"
                                + host
                                + "'");
        }
        NetPolicy policy =
                new NetPolicy(
                        new NetPolicy.Rules(false, false, java.util.Set.of(hosts), false),
                        NetPolicy.Resolver.SYSTEM,
                        null);
        return new HttpSupport(policy, EffectContext.noop(), timeout, maxBytes, FOR_HOSTS_RETRIES);
    }

    /**
     * Sends a GET, retrying what is safe to retry (a GET is).
     *
     * @param url the address, which the policy checks
     * @param headers headers to send, such as {@code Accept}
     * @return the reply, whatever its status; check {@link Reply#success()}
     * @throws IllegalArgumentException if {@code url} is not a valid URL
     * @throws ToolRefusal when the policy refuses the address, or it can't be reached
     */
    public Reply get(String url, java.util.Map<String, String> headers) {
        HttpUrl parsed = url == null ? null : HttpUrl.parse(url);
        if (parsed == null) throw new IllegalArgumentException("not a valid URL: " + url);
        Request.Builder request = new Request.Builder().url(parsed).get();
        headers.forEach(request::header);
        return send(request.build(), Retry.ALL);
    }

    /** The most bytes of a body this layer reads. */
    public long maxBytes() {
        return maxBytes;
    }

    /**
     * The same layer reading up to {@code limit} bytes of a body: for pagination, whose whole answer
     * may be larger than one page.
     */
    public HttpSupport withLimit(long limit) {
        return new HttpSupport(policy, context, timeout, limit, retries, sslSocketFactory, trust);
    }

    /**
     * Sends the request, retrying as {@code mode} allows.
     *
     * @throws ToolRefusal when the policy refuses it, or it can't be sent at all
     * @throws UnknownOutcomeException when it may have been delivered and mode doesn't allow
     *     repeating it
     */
    public Reply send(Request request, Retry mode) {
        int attempt = 0;
        while (true) {
            Reply reply;
            try {
                reply = exchange(request);
            } catch (UnsentFailure e) {
                if (mode == Retry.NONE || attempt >= retries)
                    throw new ToolRefusal(
                            "couldn't reach " + request.url().host() + " (" + e.kind + ")");
                backoff(attempt++, null);
                continue;
            } catch (MaybeSentFailure e) {
                if (mode != Retry.ALL) {
                    throw new UnknownOutcomeException(
                            "no complete answer from "
                                    + request.url().host()
                                    + " ("
                                    + e.kind
                                    + "); the request may have been delivered");
                }
                if (attempt >= retries)
                    throw new ToolRefusal(
                            "no answer from " + request.url().host() + " (" + e.kind + ")");
                backoff(attempt++, null);
                continue;
            }
            boolean retriableStatus = reply.status() == 429 || reply.status() >= 500;
            if (retriableStatus && mode != Retry.NONE && attempt < retries) {
                Duration wait = retryAfter(reply).orElse(null);
                if (wait == null || wait.compareTo(MAX_RETRY_AFTER) <= 0) {
                    backoff(attempt++, wait);
                    continue;
                }
            }
            return reply;
        }
    }

    /** How long the reply asks us to wait, if it says. */
    public Optional<Duration> retryAfter(Reply reply) {
        String value = reply.headers().get("Retry-After");
        if (value == null) return Optional.empty();
        String v = value.trim();
        try {
            return Optional.of(Duration.ofSeconds(Long.parseLong(v)));
        } catch (NumberFormatException notSeconds) {
            try {
                Instant at =
                        ZonedDateTime.parse(v, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant();
                Duration d = Duration.between(context.clock().instant(), at);
                return Optional.of(d.isNegative() ? Duration.ZERO : d);
            } catch (DateTimeParseException e) {
                return Optional.empty();
            }
        }
    }

    // ── One exchange, following redirects ────────────────────────────────────────────────────

    private Reply exchange(Request original) {
        Request request = original;
        for (int hop = 0; ; hop++) {
            Reply reply = singleHop(request);
            if (!policy.rules().followRedirects()
                    || reply.status() < 300
                    || reply.status() >= 400
                    || reply.header("Location").isEmpty()) {
                return reply;
            }
            if (hop >= MAX_REDIRECTS)
                throw new ToolRefusal("refused: more than " + MAX_REDIRECTS + " redirects");
            HttpUrl target = request.url().resolve(reply.header("Location").get());
            if (target == null)
                throw new ToolRefusal("refused: a redirect to an address that can't be read");
            String refusal = redirectProblem(request.url(), target);
            if (refusal != null) throw new ToolRefusal("refused: " + refusal);
            Request.Builder next = request.newBuilder().url(target);
            if (!sameOrigin(request.url(), target)) {
                // Like a browser or OkHttp itself: a credential meant for one origin is not sent to
                // another.
                for (String name : request.headers().names())
                    if (Options.isSecretHeader(name)) next.removeHeader(name);
            }
            request = next.build();
        }
    }

    private static boolean sameOrigin(HttpUrl a, HttpUrl b) {
        return a.scheme().equals(b.scheme())
                && a.host().equalsIgnoreCase(b.host())
                && a.port() == b.port();
    }

    /** Why a redirect from one URL to another must not be followed, or null. */
    public static String redirectProblem(HttpUrl from, HttpUrl to) {
        if (from.isHttps() && !to.isHttps()) return "a redirect from https to http";
        return null;
    }

    private Reply singleHop(Request request) {
        String problem = policy.checkUrl(request.url());
        if (problem != null) throw new ToolRefusal("refused: " + problem);
        List<InetAddress> checked;
        try {
            checked = policy.resolveChecked(request.url().host());
        } catch (UnknownHostException e) {
            throw new UnsentFailure("unknown host");
        }
        // Connect to exactly the addresses that were checked; anything else (a proxy) resolves
        // normally.
        String host = request.url().host();
        Dns pinned = name -> name.equalsIgnoreCase(host) ? checked : Dns.SYSTEM.lookup(name);
        try (Response response =
                client.newBuilder().dns(pinned).build().newCall(request).execute()) {
            ResponseBody body = response.body();
            Limits.Capped capped =
                    body == null ? new Limits.Capped(new byte[0], false) : readBody(body);
            String type = response.header("Content-Type");
            return new Reply(
                    response.code(),
                    response.message(),
                    type,
                    capped.bytes(),
                    capped.truncated(),
                    response.headers());
        } catch (IOException e) {
            throw classify(e);
        }
    }

    private Limits.Capped readBody(ResponseBody body) throws IOException {
        return Limits.readCapped(body.byteStream(), maxBytes);
    }

    private static RuntimeException classify(IOException e) {
        Throwable t = e;
        while (t != null) {
            if (t instanceof ConnectException
                    || t instanceof UnknownHostException
                    || t instanceof SSLHandshakeException) {
                return new UnsentFailure(
                        t instanceof UnknownHostException
                                ? "unknown host"
                                : t instanceof SSLHandshakeException
                                        ? "TLS failed"
                                        : "connection refused");
            }
            if (t instanceof SocketTimeoutException s
                    && s.getMessage() != null
                    && s.getMessage().toLowerCase(Locale.ROOT).contains("connect")) {
                return new UnsentFailure("connect timed out");
            }
            t = t.getCause();
        }
        // OkHttp's whole-call timeout surfaces as an InterruptedIOException, not a SocketTimeoutException
        boolean timedOut = false;
        for (Throwable c = e; c != null && !timedOut; c = c.getCause())
            timedOut = c instanceof SocketTimeoutException || c instanceof java.io.InterruptedIOException;
        return new MaybeSentFailure(timedOut ? "timed out" : "connection lost");
    }

    private void backoff(int attempt, Duration retryAfter) {
        Duration wait =
                retryAfter != null ? retryAfter : Duration.ofSeconds(1L << Math.min(attempt, 4));
        try {
            context.sleeper().sleep(wait);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new ToolRefusal("interrupted while waiting to retry");
        }
    }

    private static final class UnsentFailure extends RuntimeException {
        final String kind;

        UnsentFailure(String kind) {
            super(kind, null, false, false);
            this.kind = kind;
        }
    }

    private static final class MaybeSentFailure extends RuntimeException {
        final String kind;

        MaybeSentFailure(String kind) {
            super(kind, null, false, false);
            this.kind = kind;
        }
    }
}
