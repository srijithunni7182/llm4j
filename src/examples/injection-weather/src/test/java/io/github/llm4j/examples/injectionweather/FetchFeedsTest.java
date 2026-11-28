package io.github.llm4j.examples.injectionweather;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.llm4j.agent.task.TaskContext;
import io.github.llm4j.agent.task.TaskEffect;
import io.github.llm4j.agent.task.TaskResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class FetchFeedsTest {

    private static final String RSS = "<rss><channel><item><title>a</title></item><item><title>b</title></item></channel></rss>";

    private static final List<FeedSource> TWO =
            List.of(new FeedSource("one", "https://one.example/feed", 10), new FeedSource("two", "https://two.example/feed", 10));

    @Test
    void numbersTheItemsOfEveryFeedInOrder() throws Exception {
        FetchFeeds task = new FetchFeeds(TWO, url -> RSS);

        TaskResult result = task.run(TaskContext.of(Map.of(), Map.of()));

        assertThat(result.outcome()).isEqualTo("ok");
        List<Map<String, Object>> items = items(result);
        assertThat(items).extracting(i -> i.get("id")).containsExactly("i1", "i2", "i3", "i4");
        assertThat(items).extracting(i -> i.get("source")).containsExactly("one", "one", "two", "two");
        assertThat(result.data().get("count")).isEqualTo(4);
    }

    @Test
    void reportsAFeedThatFailedAndKeepsTheOthers() throws Exception {
        FetchFeeds task =
                new FetchFeeds(TWO, url -> {
                    if (url.contains("one")) throw new Fetcher.Unavailable(url + " answered 503 Service Unavailable");
                    return RSS;
                });

        TaskResult result = task.run(TaskContext.of(Map.of(), Map.of()));

        assertThat(result.outcome()).isEqualTo("ok");
        assertThat(items(result)).hasSize(2);
        assertThat(feeds(result))
                .anySatisfy(f -> {
                    assertThat(f).containsEntry("name", "one").containsEntry("items", 0);
                    assertThat((String) f.get("problem")).contains("503");
                })
                .anySatisfy(f -> assertThat(f).containsEntry("name", "two").containsEntry("items", 2).doesNotContainKey("problem"));
    }

    @Test
    void reportsAFeedThatIsNotAFeed() throws Exception {
        FetchFeeds task = new FetchFeeds(TWO.subList(0, 1), url -> "<html></html>");

        TaskResult result = task.run(TaskContext.of(Map.of(), Map.of()));

        assertThat(result.outcome()).isEqualTo("no_items");
        assertThat((String) feeds(result).get(0).get("problem")).contains("neither RSS nor Atom");
    }

    @Test
    void saysSoWhenNoFeedGaveAnything() throws Exception {
        FetchFeeds task = new FetchFeeds(TWO, url -> {
            throw new Fetcher.Unavailable("down");
        });

        TaskResult result = task.run(TaskContext.of(Map.of(), Map.of()));

        assertThat(result.outcome()).isEqualTo("no_items");
        assertThat(result.reason()).contains("none of the 2 feeds");
    }

    @Test
    void onlyReads() {
        assertThat(new FetchFeeds(TWO, url -> RSS).effect()).isEqualTo(TaskEffect.READS);
        assertThat(new FetchFeeds(TWO, url -> RSS).getName()).isEqualTo("FetchFeeds");
    }

    @Test
    void readsItsSourcesFromAFile(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("sources.json");
        Files.writeString(file, "{\"sources\": [{\"name\": \"x\", \"url\": \"https://x.example/rss\", \"maxItems\": 3}]}");

        assertThat(FeedSource.read(file)).containsExactly(new FeedSource("x", "https://x.example/rss", 3));
    }

    @Test
    void refusesASourceThatIsNotHttps() {
        assertThatThrownBy(() -> new FeedSource("x", "http://x.example/rss", 3)).hasMessageContaining("https://");
        assertThatThrownBy(() -> new FeedSource("bad name", "https://x.example/rss", 3)).hasMessageContaining("feed name");
        assertThatThrownBy(() -> new FeedSource("x", "https://x.example/rss", 0)).hasMessageContaining("1 to 100");
    }

    @Test
    void refusesANameUsedTwice(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("sources.json");
        Files.writeString(file, "{\"sources\": [{\"name\": \"x\", \"url\": \"https://a.example/\"}, {\"name\": \"x\", \"url\": \"https://b.example/\"}]}");

        assertThatThrownBy(() -> FeedSource.read(file)).hasMessageContaining("used twice");
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> items(TaskResult r) {
        return (List<Map<String, Object>>) r.data().get("items");
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> feeds(TaskResult r) {
        return (List<Map<String, Object>>) r.data().get("feeds");
    }
}
