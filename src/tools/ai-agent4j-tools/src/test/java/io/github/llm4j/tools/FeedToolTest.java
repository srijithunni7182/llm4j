package io.github.llm4j.tools;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.llm4j.agent.tool.EffectContext;
import java.nio.file.Path;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** {@code use: feed}: one RSS or Atom feed's newest items (FRAMEWORK_GAPS G5). */
class FeedToolTest {

    static final ObjectMapper JSON = new ObjectMapper();

    static final String RSS =
            """
            <rss version="2.0" xmlns:content="http://purl.org/rss/1.0/modules/content/"><channel>
              <item><title>First</title><link>https://example.com/1</link><pubDate>Fri, 27 Nov 2026</pubDate>
                <description>short</description><content:encoded>&lt;p&gt;The &lt;b&gt;whole&lt;/b&gt; post &amp;amp; more&lt;/p&gt;</content:encoded></item>
              <item><title>Second</title><link>https://example.com/2</link><description>Two</description></item>
              <item><title>Third</title><description>Three</description></item>
            </channel></rss>
            """;

    private static JsonNode read(String xml, int maxItems, int maxText, Map<String, Object> args) throws Exception {
        FeedTool tool = new FeedTool("News", "https://example.com/feed", url -> xml, maxItems, maxText, EffectContext.noop());
        return JSON.readTree(tool.execute(args));
    }

    @Test
    void readsAnRssFeedAsPlainTextItems() throws Exception {
        JsonNode r = read(RSS, 20, 4000, Map.of());

        assertThat(r.get("count").asInt()).isEqualTo(3);
        JsonNode first = r.get("items").get(0);
        assertThat(first.get("title").asText()).isEqualTo("First");
        assertThat(first.get("link").asText()).isEqualTo("https://example.com/1");
        assertThat(first.get("published").asText()).isEqualTo("Fri, 27 Nov 2026");
        assertThat(first.get("text").asText()).isEqualTo("The whole post & more");
        assertThat(r.get("feed").asText()).isEqualTo("https://example.com/feed");
    }

    @Test
    void readsAtomAndRdf() throws Exception {
        String atom = "<feed xmlns=\"http://www.w3.org/2005/Atom\"><entry><title>v2</title><link rel=\"self\" href=\"https://x/self\"/><link rel=\"alternate\" href=\"https://x/v2\"/><updated>2026-11-27</updated><summary>notes</summary></entry></feed>";
        String rdf = "<rdf:RDF xmlns:rdf=\"http://www.w3.org/1999/02/22-rdf-syntax-ns#\" xmlns=\"http://purl.org/rss/1.0/\"><item><title>Paper</title><link>https://arxiv.org/abs/1</link></item></rdf:RDF>";

        JsonNode a = read(atom, 20, 4000, Map.of()).get("items").get(0);
        assertThat(a.get("link").asText()).isEqualTo("https://x/v2");
        assertThat(a.get("published").asText()).isEqualTo("2026-11-27");
        assertThat(a.get("text").asText()).isEqualTo("notes");
        assertThat(read(rdf, 20, 4000, Map.of()).get("items").get(0).get("title").asText()).isEqualTo("Paper");
    }

    @Test
    void takesNoMoreThanItsMaximumOrTheMaxAskedAndCutsLongText() throws Exception {
        assertThat(read(RSS, 2, 4000, Map.of()).get("count").asInt()).isEqualTo(2);
        assertThat(read(RSS, 20, 4000, Map.of("max", 1)).get("count").asInt()).isEqualTo(1);
        assertThat(read(RSS, 2, 4000, Map.of("max", 50)).get("count").asInt()).isEqualTo(2);
        assertThat(read(RSS, 20, 100, Map.of()).get("items").get(0).get("text").asText()).hasSizeLessThanOrEqualTo(100);
    }

    @Test
    void refusesADoctypeSoNoEntityIsExpanded() {
        String xxe = "<?xml version=\"1.0\"?><!DOCTYPE rss [<!ENTITY x SYSTEM \"file:///etc/passwd\">]><rss><channel><item><title>&x;</title></item></channel></rss>";
        FeedTool tool = new FeedTool("News", "https://example.com/feed", url -> xxe, 20, 4000, EffectContext.noop());

        assertThat(tool.execute(Map.of())).startsWith("Error:").contains("declares a document type").doesNotContain("root:");
    }

    @Test
    void saysWhenThePageIsNotAFeedOrMaxIsNotANumber() {
        FeedTool html = new FeedTool("News", "https://example.com/feed", url -> "<html><body>x</body></html>", 20, 4000, EffectContext.noop());
        assertThat(html.execute(Map.of())).contains("neither an RSS nor an Atom feed");
        FeedTool rss = new FeedTool("News", "https://example.com/feed", url -> RSS, 20, 4000, EffectContext.noop());
        assertThat(rss.execute(Map.of("max", "lots"))).contains("max: must be a whole number");
    }

    @Test
    void theAddressIsAnHttpsAddressTheScriptGives(@org.junit.jupiter.api.io.TempDir Path dir) {
        FeedKind kind = new FeedKind();
        assertThat(kind.check(Map.of("url", "http://example.com/feed"), dir)).contains("must be an https:// address");
        assertThat(kind.check(Map.of(), dir)).contains("url");
        assertThat(kind.check(Map.of("url", "https://example.com/feed", "max_items", "0"), dir)).contains("max_items");
        assertThat(kind.check(Map.of("url", "https://example.com/feed"), dir)).isNull();
    }

    @Test
    void whatItReturnsIsUntrustedContentForTheAudit() {
        var profile = new FeedKind().profile(Map.of("url", "https://example.com/feed"));
        assertThat(profile.untrusted()).isTrue();
        assertThat(profile.outward()).isFalse();
        assertThat(new FeedKind().uncheckedResult(Map.of())).containsExactly("items");
    }

    @Test
    void plainTextKeepsWordsApartWhereBlocksWere() {
        assertThat(FeedXml.plain("<p>One</p><p>Two &amp; <i>three</i></p>")).isEqualTo("One Two & three");
        assertThatThrownBy(() -> FeedXml.items("not xml", 5, 100)).isInstanceOf(ToolRefusal.class);
    }
}
