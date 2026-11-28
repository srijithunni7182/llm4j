package io.github.llm4j.examples.injectionweather;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import org.junit.jupiter.api.Test;

class FeedParserTest {

    private final FeedParser parser = new FeedParser();

    @Test
    void readsTheItemsOfAnRssFeed() {
        String rss =
                """
                <?xml version="1.0"?>
                <rss version="2.0"><channel><title>News</title>
                  <item><title>First</title><link>https://example.com/1</link><guid>g1</guid>
                    <pubDate>Fri, 27 Nov 2026 10:00:00 GMT</pubDate><description>&lt;p&gt;Hello &amp;amp; welcome&lt;/p&gt;</description></item>
                  <item><title>Second</title><link>https://example.com/2</link><description>Plain</description></item>
                </channel></rss>
                """;

        List<FeedItem> items = parser.parse("news", rss, 10);

        assertThat(items).hasSize(2);
        FeedItem first = items.get(0);
        assertThat(first.source()).isEqualTo("news");
        assertThat(first.title()).isEqualTo("First");
        assertThat(first.link()).isEqualTo("https://example.com/1");
        assertThat(first.published()).isEqualTo("Fri, 27 Nov 2026 10:00:00 GMT");
        assertThat(first.body()).isEqualTo("<p>Hello &amp; welcome</p>");
        assertThat(items.get(1).body()).isEqualTo("Plain");
    }

    @Test
    void prefersTheFullContentOfAnRssItemToItsDescription() {
        String rss =
                """
                <rss version="2.0" xmlns:content="http://purl.org/rss/1.0/modules/content/"><channel>
                  <item><title>T</title><description>short</description><content:encoded>the whole post</content:encoded></item>
                </channel></rss>
                """;

        assertThat(parser.parse("s", rss, 10)).singleElement().extracting(FeedItem::body).isEqualTo("the whole post");
    }

    @Test
    void readsTheEntriesOfAnAtomFeed() {
        String atom =
                """
                <feed xmlns="http://www.w3.org/2005/Atom"><title>Releases</title>
                  <entry><id>tag:github.com,2008:Repository/1/v2.0</id><title>v2.0</title>
                    <link rel="alternate" type="text/html" href="https://github.com/o/r/releases/tag/v2.0"/>
                    <updated>2026-11-27T10:00:00Z</updated><content type="html">&lt;h2&gt;Notes&lt;/h2&gt;</content></entry>
                  <entry><title>Only a summary</title><link href="https://example.com/a"/><summary>sum</summary></entry>
                </feed>
                """;

        List<FeedItem> items = parser.parse("releases", atom, 10);

        assertThat(items).hasSize(2);
        assertThat(items.get(0).link()).isEqualTo("https://github.com/o/r/releases/tag/v2.0");
        assertThat(items.get(0).published()).isEqualTo("2026-11-27T10:00:00Z");
        assertThat(items.get(0).body()).isEqualTo("<h2>Notes</h2>");
        assertThat(items.get(1).body()).isEqualTo("sum");
    }

    @Test
    void readsAnRdfFeedLikeArxivs() {
        String rdf =
                """
                <rdf:RDF xmlns:rdf="http://www.w3.org/1999/02/22-rdf-syntax-ns#" xmlns="http://purl.org/rss/1.0/">
                  <channel><title>cs.CR</title></channel>
                  <item><title>A paper</title><link>https://arxiv.org/abs/1</link><description>Abstract.</description></item>
                </rdf:RDF>
                """;

        assertThat(parser.parse("arxiv", rdf, 10)).singleElement().extracting(FeedItem::title).isEqualTo("A paper");
    }

    @Test
    void takesNoMoreItemsThanAsked() {
        StringBuilder rss = new StringBuilder("<rss><channel>");
        for (int i = 0; i < 20; i++) rss.append("<item><title>t").append(i).append("</title></item>");
        rss.append("</channel></rss>");

        assertThat(parser.parse("s", rss.toString(), 5)).hasSize(5);
    }

    @Test
    void cutsALongBody() {
        String rss = "<rss><channel><item><title>t</title><description>" + "x".repeat(FeedItem.MAX_BODY + 50) + "</description></item></channel></rss>";

        assertThat(parser.parse("s", rss, 1).get(0).body()).hasSize(FeedItem.MAX_BODY);
    }

    @Test
    void refusesADoctypeSoNoEntityCanBeExpanded() {
        String xxe =
                """
                <?xml version="1.0"?>
                <!DOCTYPE rss [<!ENTITY xxe SYSTEM "file:///etc/passwd">]>
                <rss><channel><item><title>&xxe;</title></item></channel></rss>
                """;

        assertThatThrownBy(() -> parser.parse("s", xxe, 10))
                .isInstanceOf(FeedParser.NotAFeed.class)
                .hasMessageContaining("s");
    }

    @Test
    void saysWhenTheTextIsNotAFeed() {
        assertThatThrownBy(() -> parser.parse("s", "<html><body>hi</body></html>", 10))
                .isInstanceOf(FeedParser.NotAFeed.class)
                .hasMessageContaining("neither RSS nor Atom");
        assertThatThrownBy(() -> parser.parse("s", "not xml", 10)).isInstanceOf(FeedParser.NotAFeed.class);
    }
}
