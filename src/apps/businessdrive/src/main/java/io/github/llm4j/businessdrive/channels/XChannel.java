package io.github.llm4j.businessdrive.channels;

import com.fasterxml.jackson.databind.JsonNode;
import io.github.llm4j.businessdrive.net.Web;
import java.util.Map;
import java.util.Objects;
import java.util.function.Supplier;

/**
 * Posts to X through API v2 ({@code POST /2/tweets}) with an OAuth 2.0 user token that has the
 * {@code tweet.write} scope. X counts every link as 23 characters; the limit here counts it as
 * written, which is never shorter, so a post under the limit always fits.
 */
public final class XChannel implements Channel {

    static final String HOST = "api.x.com";

    private final Web web;
    private final Supplier<String> token;

    /** @param token the user access token, resolved per request for {@value #HOST} */
    public XChannel(Web web, Supplier<String> token) {
        this.web = Objects.requireNonNull(web, "web");
        this.token = Objects.requireNonNull(token, "token");
    }

    @Override
    public String name() {
        return "x";
    }

    @Override
    public int limit() {
        return 280;
    }

    @Override
    public String format() {
        return "one post for X, no hashtags beyond two";
    }

    @Override
    public Receipt publish(String text) {
        Web.Response reply = web.post("https://" + HOST + "/2/tweets", Map.of("Authorization", "Bearer " + token.get()), "application/json", Json.write(Map.of("text", text)));
        if (!reply.ok()) throw new PublishFailed("X refused the post (HTTP " + reply.status() + ")");
        JsonNode data = Json.read(reply.body()).path("data");
        String id = data.path("id").asText("");
        return new Receipt(id, id.matches("[0-9]+") ? "https://x.com/i/web/status/" + id : "");
    }
}
