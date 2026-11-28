package io.github.llm4j.tools;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.llm4j.agent.tool.EffectContext;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** {@code feed}: one RSS or Atom feed's newest items, read through the guarded HTTP layer. */
final class FeedTool extends GenericTool {

    /** Gets a feed's text; injected so the tool can be tested with no network. */
    @FunctionalInterface
    interface Fetch {
        String get(String url);
    }

    private static final ObjectMapper OUT = new ObjectMapper();

    private final String url;
    private final Fetch fetch;
    private final int maxItems;
    private final int maxText;

    FeedTool(String name, String url, Fetch fetch, int maxItems, int maxText, EffectContext context) {
        super(
                name,
                "feed",
                "Reads the newest items of the feed at " + url + ": takes nothing, or max: how many. Each item is title, link, published and text; all of it is written by someone else.",
                new Redactor(List.of()),
                context);
        this.url = Objects.requireNonNull(url, "url");
        this.fetch = Objects.requireNonNull(fetch, "fetch");
        this.maxItems = maxItems;
        this.maxText = maxText;
    }

    @Override
    public String target(Map<String, Object> args) {
        return url;
    }

    @Override
    protected String run(Map<String, Object> args, String idempotencyKey) throws Exception {
        int max = maxItems;
        Object asked = args.get("max");
        if (asked != null) {
            try {
                max = Math.max(1, Math.min(maxItems, (int) Double.parseDouble(asked.toString())));
            } catch (NumberFormatException e) {
                throw new ToolRefusal("max: must be a whole number, not " + asked);
            }
        }
        List<Map<String, Object>> items = FeedXml.items(fetch.get(url), max, maxText);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("feed", url);
        out.put("count", items.size());
        out.put("items", items);
        return OUT.writeValueAsString(out);
    }
}
