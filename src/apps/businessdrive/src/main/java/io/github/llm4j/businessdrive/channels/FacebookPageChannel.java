package io.github.llm4j.businessdrive.channels;

import io.github.llm4j.businessdrive.net.Web;
import java.util.Map;
import java.util.Objects;
import java.util.function.Supplier;

/**
 * Posts to a Facebook page the company owns, through the Graph API ({@code POST /<page-id>/feed}),
 * with a page access token that has {@code pages_manage_posts}.
 */
public final class FacebookPageChannel implements Channel {

    static final String HOST = "graph.facebook.com";

    private final Web web;
    private final String page;
    private final Supplier<String> token;

    /**
     * @param page the page's numeric id
     * @param token the page access token, resolved per request for {@value #HOST}
     */
    public FacebookPageChannel(Web web, String page, Supplier<String> token) {
        this.web = Objects.requireNonNull(web, "web");
        if (page == null || !page.matches("[0-9]{1,30}")) throw new IllegalArgumentException("the facebook channel's target is the page's numeric id, not '" + page + "'");
        this.page = page;
        this.token = Objects.requireNonNull(token, "token");
    }

    @Override
    public String name() {
        return "facebook";
    }

    @Override
    public int limit() {
        return 1500;
    }

    @Override
    public String format() {
        return "a Facebook page post of two short paragraphs";
    }

    @Override
    public Receipt publish(String text) {
        Web.Response reply = web.post("https://" + HOST + "/v21.0/" + page + "/feed", Map.of("Authorization", "Bearer " + token.get()), "application/json", Json.write(Map.of("message", text)));
        if (!reply.ok()) throw new PublishFailed("Facebook refused the post (HTTP " + reply.status() + ")");
        String id = Json.read(reply.body()).path("id").asText("");
        return new Receipt(id, id.matches("[0-9]+_[0-9]+") ? "https://www.facebook.com/" + id : "");
    }
}
