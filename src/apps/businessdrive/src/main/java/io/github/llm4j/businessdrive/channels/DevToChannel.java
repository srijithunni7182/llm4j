package io.github.llm4j.businessdrive.channels;

import com.fasterxml.jackson.databind.JsonNode;
import io.github.llm4j.businessdrive.net.Web;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.function.Supplier;

/**
 * Publishes an article on DEV ({@code POST https://dev.to/api/articles}) with an API key. The text
 * is Markdown whose first line is the title ({@code # Title}); the rest is the body.
 */
public final class DevToChannel implements Channel {

    static final String HOST = "dev.to";

    private final Web web;
    private final Supplier<String> apiKey;

    /** @param apiKey the DEV API key, resolved per request for {@value #HOST} */
    public DevToChannel(Web web, Supplier<String> apiKey) {
        this.web = Objects.requireNonNull(web, "web");
        this.apiKey = Objects.requireNonNull(apiKey, "apiKey");
    }

    @Override
    public String name() {
        return "blog";
    }

    @Override
    public int limit() {
        return 8000;
    }

    @Override
    public String format() {
        return "an article in Markdown: a first line '# ' and the title, then 400 to 700 words";
    }

    @Override
    public Receipt publish(String text) {
        String[] parts = text.strip().split("\n", 2);
        if (parts.length < 2 || !parts[0].startsWith("# ") || parts[0].length() < 4)
            throw new PublishFailed("the article has no title line ('# Title') followed by a body, so it was not published");
        Map<String, Object> article = new LinkedHashMap<>();
        article.put("title", parts[0].substring(2).strip());
        article.put("body_markdown", parts[1].strip());
        article.put("published", true);
        Web.Response reply = web.post("https://" + HOST + "/api/articles", Map.of("api-key", apiKey.get()), "application/json", Json.write(Map.of("article", article)));
        if (!reply.ok()) throw new PublishFailed("DEV refused the article (HTTP " + reply.status() + ")");
        JsonNode created = Json.read(reply.body());
        return new Receipt(created.path("id").asText(""), created.path("url").asText(""));
    }
}
