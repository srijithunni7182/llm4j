package io.github.llm4j.businessdrive.channels;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.llm4j.businessdrive.net.Web;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class AdaptersTest {

    private static final ObjectMapper JSON = new ObjectMapper();

    /** A web that answers every POST with {@code status} and {@code body}, and keeps each request. */
    static final class FakeWeb implements Web {
        record Request(String method, String url, Map<String, String> headers, String body) {}

        final List<Request> requests = new ArrayList<>();
        private final int status;
        private final String body;

        FakeWeb(int status, String body) {
            this.status = status;
            this.body = body;
        }

        @Override
        public Response get(String url, Map<String, String> headers) {
            requests.add(new Request("GET", url, headers, ""));
            return new Response(status, body);
        }

        @Override
        public Response post(String url, Map<String, String> headers, String contentType, String body) {
            requests.add(new Request("POST", url, headers, body));
            return new Response(status, this.body);
        }

        JsonNode lastBody() throws Exception {
            return JSON.readTree(requests.get(requests.size() - 1).body());
        }
    }

    @Test
    void linkedInPostsAsTheOrganisationWithAVersionAndEscapedText() throws Exception {
        FakeWeb web = new FakeWeb(201, "");
        new LinkedInChannel(web, "12345", () -> "token-1").publish("New (beta): reminders #invoicing https://x.example/go/a");
        FakeWeb.Request r = web.requests.get(0);
        assertThat(r.url()).isEqualTo("https://api.linkedin.com/rest/posts");
        assertThat(r.headers()).containsEntry("Authorization", "Bearer token-1").containsEntry("LinkedIn-Version", LinkedInChannel.API_VERSION)
                .containsEntry("X-Restli-Protocol-Version", "2.0.0");
        JsonNode body = web.lastBody();
        assertThat(body.path("author").asText()).isEqualTo("urn:li:organization:12345");
        assertThat(body.path("commentary").asText()).isEqualTo("New \\(beta\\): reminders \\#invoicing https://x.example/go/a");
        assertThat(body.path("lifecycleState").asText()).isEqualTo("PUBLISHED");
    }

    @Test
    void linkedInRefusesATargetThatIsNotAnOrganisationId() {
        assertThatThrownBy(() -> new LinkedInChannel(new FakeWeb(200, ""), "urn:li:person:1", () -> "t")).hasMessageContaining("numeric id");
    }

    @Test
    void xPostsTheTextAndReturnsThePostsAddress() throws Exception {
        FakeWeb web = new FakeWeb(201, "{\"data\":{\"id\":\"1850000000000000000\",\"text\":\"hi\"}}");
        Channel.Receipt receipt = new XChannel(web, () -> "user-token").publish("hi");
        assertThat(web.requests.get(0).url()).isEqualTo("https://api.x.com/2/tweets");
        assertThat(web.lastBody().path("text").asText()).isEqualTo("hi");
        assertThat(receipt.url()).isEqualTo("https://x.com/i/web/status/1850000000000000000");
    }

    @Test
    void facebookPostsToThePagesFeed() throws Exception {
        FakeWeb web = new FakeWeb(200, "{\"id\":\"111_222\"}");
        Channel.Receipt receipt = new FacebookPageChannel(web, "111", () -> "page-token").publish("hello");
        assertThat(web.requests.get(0).url()).isEqualTo("https://graph.facebook.com/v21.0/111/feed");
        assertThat(web.lastBody().path("message").asText()).isEqualTo("hello");
        assertThat(receipt.url()).isEqualTo("https://www.facebook.com/111_222");
    }

    @Test
    void devToTakesTheTitleFromTheFirstLine() throws Exception {
        FakeWeb web = new FakeWeb(201, "{\"id\":7,\"url\":\"https://dev.to/ledgerline/reminders-1\"}");
        Channel.Receipt receipt = new DevToChannel(web, () -> "api-key-1").publish("# Automatic reminders\n\nBody text.");
        assertThat(web.requests.get(0).headers()).containsEntry("api-key", "api-key-1");
        JsonNode article = web.lastBody().path("article");
        assertThat(article.path("title").asText()).isEqualTo("Automatic reminders");
        assertThat(article.path("body_markdown").asText()).isEqualTo("Body text.");
        assertThat(receipt.url()).isEqualTo("https://dev.to/ledgerline/reminders-1");
    }

    @Test
    void devToRefusesAnArticleWithNoTitleAndSendsNothing() {
        FakeWeb web = new FakeWeb(201, "{}");
        assertThatThrownBy(() -> new DevToChannel(web, () -> "k").publish("Just a body")).isInstanceOf(Channel.PublishFailed.class);
        assertThat(web.requests).isEmpty();
    }

    @Test
    void aRefusalNamesTheStatusAndNeverTheToken() {
        FakeWeb web = new FakeWeb(401, "{\"error\":\"bad token-secret-1\"}");
        assertThatThrownBy(() -> new XChannel(web, () -> "token-secret-1").publish("hi"))
                .isInstanceOf(Channel.PublishFailed.class).hasMessageContaining("HTTP 401").hasMessageNotContaining("token-secret-1");
    }

    @Test
    void sendGridSendsPlainTextWithTheUnsubscribeHeaders() throws Exception {
        FakeWeb web = new FakeWeb(202, "");
        new SendGridMailer(web, () -> "sg-key").send(new Mailer.Mail("news@a.example", "ana@b.example", "Hi", "Body",
                Map.of("List-Unsubscribe", "<https://d.example/u/w/t>")));
        assertThat(web.requests.get(0).url()).isEqualTo("https://api.sendgrid.com/v3/mail/send");
        JsonNode body = web.lastBody();
        assertThat(body.path("personalizations").get(0).path("to").get(0).path("email").asText()).isEqualTo("ana@b.example");
        assertThat(body.path("content").get(0).path("type").asText()).isEqualTo("text/plain");
        assertThat(body.path("headers").path("List-Unsubscribe").asText()).isEqualTo("<https://d.example/u/w/t>");
    }

    @Test
    void theTokenIsReadPerRequest() {
        FakeWeb web = new FakeWeb(201, "{}");
        int[] reads = {0};
        XChannel x = new XChannel(web, () -> "t" + (++reads[0]));
        x.publish("a");
        x.publish("b");
        assertThat(web.requests).extracting(r -> r.headers().get("Authorization")).containsExactly("Bearer t1", "Bearer t2");
    }
}
