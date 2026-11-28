package io.github.llm4j.examples.injectionweather;

import io.github.llm4j.agent.task.Task;
import io.github.llm4j.agent.task.TaskContext;
import io.github.llm4j.agent.task.TaskEffect;
import io.github.llm4j.agent.task.TaskResult;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Supplier;

/**
 * {@code run FetchFeeds() -> feed}: reads every feed in the sources list and returns their items,
 * numbered {@code i1}, {@code i2}, ... in order, with a line per feed saying how many items it gave
 * or why it gave none. A feed that fails never stops the others.
 *
 * <p>Outcome {@code ok} when at least one item was read, else {@code no_items}. It only reads.
 */
public final class FetchFeeds implements Task {

    /** The name the script uses. */
    public static final String NAME = "FetchFeeds";

    /** Where the no-argument constructor looks for its sources: beside the script, else the working directory. */
    public static final Path DEFAULT_SOURCES = Path.of("sources.json");

    private final Supplier<List<FeedSource>> sources;
    private final Supplier<Fetcher> fetcher;
    private final FeedParser parser = new FeedParser();

    /**
     * For {@code weave}, which finds tasks by their class: reads {@link #DEFAULT_SOURCES} beside the
     * script when it runs, never when it is made.
     */
    public FetchFeeds() {
        this.sources = null;
        this.fetcher = null;
    }

    /** Reads the given feeds with the given fetcher. */
    public FetchFeeds(List<FeedSource> sources, Fetcher fetcher) {
        List<FeedSource> copy = List.copyOf(Objects.requireNonNull(sources, "sources"));
        Objects.requireNonNull(fetcher, "fetcher");
        this.sources = () -> copy;
        this.fetcher = () -> fetcher;
    }

    @Override
    public String getName() {
        return NAME;
    }

    @Override
    public String getDescription() {
        return "Reads the public feeds in the sources list and numbers their items.";
    }

    @Override
    public TaskEffect effect() {
        return TaskEffect.READS;
    }

    @Override
    public TaskResult run(TaskContext context) {
        // without sources given, read sources.json beside the script, as a tool's root would be
        List<FeedSource> list =
                sources != null
                        ? sources.get()
                        : FeedSource.read(context.scriptDirectory().map(d -> d.resolve(DEFAULT_SOURCES)).orElse(DEFAULT_SOURCES));
        Fetcher fetch = fetcher != null ? fetcher.get() : Fetcher.policed(list);
        List<Map<String, Object>> items = new ArrayList<>();
        List<Map<String, Object>> feeds = new ArrayList<>();
        for (FeedSource source : list) {
            Map<String, Object> line = new LinkedHashMap<>();
            line.put("name", source.name());
            line.put("url", source.url());
            try {
                List<FeedItem> got = parser.parse(source.name(), fetch.get(source.url()), source.maxItems());
                for (FeedItem item : got) {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("id", "i" + (items.size() + 1));
                    m.putAll(item.toMap());
                    items.add(m);
                }
                line.put("items", got.size());
            } catch (Fetcher.Unavailable | FeedParser.NotAFeed e) {
                line.put("items", 0);
                line.put("problem", e.getMessage());
            }
            feeds.add(line);
        }
        TaskResult result = items.isEmpty()
                ? TaskResult.outcome("no_items").reason("none of the " + list.size() + " feeds gave an item")
                : TaskResult.ok();
        return result.with("items", items).with("feeds", feeds).with("count", items.size());
    }
}
