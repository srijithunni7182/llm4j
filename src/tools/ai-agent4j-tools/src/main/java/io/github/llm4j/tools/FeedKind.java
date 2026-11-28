package io.github.llm4j.tools;

import io.github.llm4j.agent.Tool;
import io.github.llm4j.agent.tool.EffectContext;
import io.github.llm4j.agent.tool.ToolProfile;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;
import java.util.Set;
import okhttp3.HttpUrl;

/**
 * {@code tool News { use: feed  url: "https://example.com/feed.xml" }}: reads one RSS or Atom feed
 * and returns its newest items as {@code {title, link, published, text}}. The address is the
 * script's, never a model's; the request goes through the guarded HTTP layer to that host only. A
 * feed is written by someone else: what it returns is untrusted content, and the audit counts it
 * so.
 */
public final class FeedKind extends GenericKind {

    static final int DEFAULT_ITEMS = 20;
    static final int MAX_ITEMS = 200;
    static final long DEFAULT_MAX_BYTES = 2L * 1024 * 1024;
    static final long MAX_BYTES_CEILING = 16L * 1024 * 1024;
    static final int DEFAULT_TEXT = 4000;
    static final int MAX_TEXT = 50_000;
    static final Duration TIMEOUT = Duration.ofSeconds(20);
    private static final int RETRIES = 2;

    @Override
    public String name() {
        return "feed";
    }

    @Override
    public Set<String> required() {
        return Set.of("url");
    }

    @Override
    public Set<String> optional() {
        return Set.of("max_items", "max_text", "max_bytes");
    }

    /** The feed's address, which must be https. */
    static HttpUrl url(Options o) {
        HttpUrl url = HttpUrl.parse(o.require("url"));
        if (url == null || !url.isHttps())
            throw new OptionException("url: must be an https:// address of a feed, not " + o.get("url"));
        return url;
    }

    @Override
    protected void validate(Options o, Path baseDir) {
        url(o);
        o.integer("max_items", DEFAULT_ITEMS, 1, MAX_ITEMS);
        o.integer("max_text", DEFAULT_TEXT, 100, MAX_TEXT);
        o.size("max_bytes", DEFAULT_MAX_BYTES, MAX_BYTES_CEILING);
    }

    @Override
    protected Tool build(String name, Options o, Path baseDir, EffectContext context) {
        HttpUrl url = url(o);
        long maxBytes = o.size("max_bytes", DEFAULT_MAX_BYTES, MAX_BYTES_CEILING);
        NetPolicy policy = new NetPolicy(new NetPolicy.Rules(false, false, Set.of(url.host()), false), NetPolicy.Resolver.SYSTEM, url.host());
        HttpSupport http = new HttpSupport(policy, context, TIMEOUT, maxBytes, RETRIES);
        FeedTool.Fetch fetch = u -> {
            HttpSupport.Reply reply = http.get(u, Map.of("Accept", "application/rss+xml, application/atom+xml, application/xml, text/xml"));
            if (!reply.success()) throw new ToolRefusal("the feed answered " + reply.status() + " " + reply.reason());
            if (reply.truncated()) throw new ToolRefusal("the feed is larger than max_bytes (" + maxBytes + " bytes)");
            return reply.bodyText();
        };
        return new FeedTool(
                name,
                url.toString(),
                fetch,
                o.integer("max_items", DEFAULT_ITEMS, 1, MAX_ITEMS),
                o.integer("max_text", DEFAULT_TEXT, 100, MAX_TEXT),
                context);
    }

    @Override
    public ToolProfile profile(Map<String, String> options) {
        return ToolProfile.of(true, false, false, false, "reads the feed at " + options.get("url"));
    }

    /** Everything a feed says was written by someone else. */
    @Override
    public Set<String> uncheckedResult(Map<String, String> options) {
        return Set.of("items");
    }
}
