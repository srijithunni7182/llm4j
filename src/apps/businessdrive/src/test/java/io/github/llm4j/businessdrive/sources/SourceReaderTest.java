package io.github.llm4j.businessdrive.sources;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.llm4j.businessdrive.net.Html;
import io.github.llm4j.businessdrive.net.Web;
import io.github.llm4j.businessdrive.workspace.Workspace.Source;
import io.github.llm4j.secret.InMemorySecretStore;
import io.github.llm4j.secret.SecretMetadata;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

class SourceReaderTest {

    private final List<Map<String, String>> headersSeen = new ArrayList<>();

    private Web web(Map<String, String> pages) {
        return new Web() {
            @Override
            public Response get(String url, Map<String, String> headers) {
                headersSeen.add(headers);
                String page = pages.get(url);
                return page == null ? new Response(404, "") : new Response(200, page);
            }

            @Override
            public Response post(String url, Map<String, String> headers, String contentType, String body) {
                throw new AssertionError("a source never posts");
            }
        };
    }

    @Test
    void readsARepositorysDescriptionReadmeAndReleases() {
        Map<String, String> pages = Map.of(
                "https://api.github.com/repos/acme/widget", "{\"description\":\"Widgets for teams\",\"homepage\":\"https://acme.example\",\"topics\":[\"crm\",\"sales\"]}",
                "https://api.github.com/repos/acme/widget/readme", "# Widget\nWidget syncs your contacts every hour.",
                "https://api.github.com/repos/acme/widget/releases?per_page=3", "[{\"name\":\"v2.0\",\"body\":\"Adds calendar sync.\"}]");
        SourceReader reader = new SourceReader(k -> web(pages), new InMemorySecretStore());
        SourceReader.Reading r = reader.read(new Source(Source.Kind.GITHUB, "acme/widget", ""));
        assertThat(r.address()).isEqualTo("https://github.com/acme/widget");
        assertThat(r.labelled()).startsWith("SOURCE: https://github.com/acme/widget\n")
                .contains("Widgets for teams").contains("crm, sales").contains("syncs your contacts").contains("Release v2.0").contains("calendar sync");
        assertThat(headersSeen.get(0)).doesNotContainKey("Authorization");
    }

    @Test
    void aTokenGoesOnlyToTheHostItIsBoundTo() {
        InMemorySecretStore secrets = new InMemorySecretStore();
        secrets.put("acme-meta", "meta-token".toCharArray(), new SecretMetadata(Set.of("graph.facebook.com"), null, null));
        Map<String, String> pages = Map.of("https://graph.facebook.com/v21.0/123?fields=name%2Cabout%2Cdescription%2Cwebsite", "{\"name\":\"Acme\",\"about\":\"We make widgets.\"}");
        SourceReader reader = new SourceReader(k -> web(pages), secrets);
        assertThat(reader.read(new Source(Source.Kind.FACEBOOK, "123", "acme-meta")).text()).contains("We make widgets.");
        assertThat(headersSeen.get(0)).containsEntry("Authorization", "Bearer meta-token");

        secrets.put("acme-gh", "gh-token".toCharArray(), new SecretMetadata(Set.of("graph.facebook.com"), null, null));
        assertThatThrownBy(() -> reader.read(new Source(Source.Kind.GITHUB, "acme/widget", "acme-gh")))
                .hasMessageContaining("acme-gh").hasMessageNotContaining("gh-token");
    }

    @Test
    void aSourceThatCannotBeReadSaysWhichOne() {
        SourceReader reader = new SourceReader(k -> web(Map.of()), new InMemorySecretStore());
        assertThatThrownBy(() -> reader.read(new Source(Source.Kind.WEBSITE, "https://gone.example/", "")))
                .hasMessageContaining("https://gone.example/").hasMessageContaining("404");
    }

    @Test
    void htmlBecomesTextWithoutScriptsStylesOrTags() {
        String text = Html.text("<html><style>p{}</style><script>alert(1)</script><h1>Title</h1><p>One &amp; two</p><!-- note --><p>Three</p></html>");
        assertThat(text).isEqualTo("Title\nOne & two\nThree");
    }
}
