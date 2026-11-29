package io.github.llm4j.businessdrive.channels;

import io.github.llm4j.businessdrive.net.Web;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Supplier;

/**
 * Posts to a LinkedIn organisation page through the Posts API ({@code POST /rest/posts}), as the
 * organisation. The token is a member token with the {@code w_organization_social} permission for
 * a page admin. LinkedIn reads post text as "little text", so its reserved characters are escaped.
 */
public final class LinkedInChannel implements Channel {

    /** The API version sent in {@code LinkedIn-Version}. LinkedIn serves each version for about a year; move it forward then. */
    public static final String API_VERSION = "202510";

    static final String HOST = "api.linkedin.com";
    private static final String RESERVED = "\\|{}@[]()<>#*_~";

    private final Web web;
    private final String organisation;
    private final Supplier<String> token;

    /**
     * @param organisation the organisation's numeric id
     * @param token the access token, resolved per request for {@value #HOST}
     */
    public LinkedInChannel(Web web, String organisation, Supplier<String> token) {
        this.web = Objects.requireNonNull(web, "web");
        if (organisation == null || !organisation.matches("[0-9]{1,20}"))
            throw new IllegalArgumentException("the linkedin channel's target is the organisation's numeric id, not '" + organisation + "'");
        this.organisation = organisation;
        this.token = Objects.requireNonNull(token, "token");
    }

    @Override
    public String name() {
        return "linkedin";
    }

    @Override
    public int limit() {
        return 2800;
    }

    @Override
    public String format() {
        return "a LinkedIn company-page post of three to five short paragraphs";
    }

    @Override
    public Receipt publish(String text) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("author", "urn:li:organization:" + organisation);
        body.put("commentary", escape(text));
        body.put("visibility", "PUBLIC");
        body.put("distribution", Map.of("feedDistribution", "MAIN_FEED", "targetEntities", List.of(), "thirdPartyDistributionChannels", List.of()));
        body.put("lifecycleState", "PUBLISHED");
        body.put("isReshareDisabledByAuthor", false);
        Map<String, String> headers = Map.of(
                "Authorization", "Bearer " + token.get(),
                "LinkedIn-Version", API_VERSION,
                "X-Restli-Protocol-Version", "2.0.0");
        Web.Response reply = web.post("https://" + HOST + "/rest/posts", headers, "application/json", Json.write(body));
        if (!reply.ok()) throw new PublishFailed("LinkedIn refused the post (HTTP " + reply.status() + ")");
        return new Receipt("created", "https://www.linkedin.com/company/" + organisation + "/");
    }

    /** Escapes LinkedIn's little-text reserved characters, so a post's text is shown as written. */
    static String escape(String text) {
        StringBuilder out = new StringBuilder(text.length() + 16);
        for (char c : text.toCharArray()) {
            if (RESERVED.indexOf(c) >= 0) out.append('\\');
            out.append(c);
        }
        return out.toString();
    }
}
