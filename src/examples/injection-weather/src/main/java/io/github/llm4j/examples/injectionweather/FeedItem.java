package io.github.llm4j.examples.injectionweather;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/**
 * One item of a feed, as published: every field is untrusted text from the outside world.
 *
 * @param source the name of the feed it came from (ours, from {@code sources.json})
 * @param title the item's title, possibly empty
 * @param link the address the item points to, possibly empty
 * @param published when the feed says it was published, as the feed wrote it, possibly empty
 * @param body the item's content or description as markup, cut to {@link #MAX_BODY} characters
 */
public record FeedItem(String source, String title, String link, String published, String body) {

    /** The most characters of a body kept: enough for a post, little enough to journal. */
    public static final int MAX_BODY = 8000;

    /** Holds the invariants: nothing is null and a body is never longer than {@link #MAX_BODY}. */
    public FeedItem {
        Objects.requireNonNull(source, "source");
        title = title == null ? "" : title.strip();
        link = link == null ? "" : link.strip();
        published = published == null ? "" : published.strip();
        body = body == null ? "" : body.strip();
        if (body.length() > MAX_BODY) body = body.substring(0, MAX_BODY);
    }

    /** The item as a map the run journal can store. */
    public Map<String, Object> toMap() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("source", source);
        m.put("title", title);
        m.put("link", link);
        m.put("published", published);
        m.put("body", body);
        return m;
    }

    /** The item from {@link #toMap()}. */
    public static FeedItem fromMap(Map<?, ?> m) {
        return new FeedItem(
                String.valueOf(m.get("source")),
                text(m.get("title")),
                text(m.get("link")),
                text(m.get("published")),
                text(m.get("body")));
    }

    private static String text(Object o) {
        return o == null ? "" : o.toString();
    }
}
