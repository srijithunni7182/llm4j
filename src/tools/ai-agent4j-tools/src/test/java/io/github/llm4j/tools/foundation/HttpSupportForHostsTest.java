package io.github.llm4j.tools.foundation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.llm4j.tools.HttpSupport;
import io.github.llm4j.tools.NetPolicy;
import io.github.llm4j.tools.ToolRefusal;
import io.github.llm4j.tools.support.RecordingEffects;
import java.io.IOException;
import java.time.Duration;
import java.util.Map;
import java.util.Set;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;
import org.junit.jupiter.api.Test;

/** {@link HttpSupport#forHosts}: the one-line policed client for a tool of your own. */
class HttpSupportForHostsTest {

    private static final Duration TIMEOUT = Duration.ofSeconds(5);

    private final HttpSupport http = HttpSupport.forHosts(TIMEOUT, 1024, "api.example.com", "*.wikipedia.org");

    @Test
    void refusesAHostThatIsNotListed() {
        assertThatThrownBy(() -> http.get("https://evil.example.net/x", Map.of()))
                .isInstanceOf(ToolRefusal.class)
                .hasMessageContaining("evil.example.net");
    }

    @Test
    void refusesALookalikeOfAListedHost() {
        assertThatThrownBy(() -> http.get("https://api.example.com.evil.net/x", Map.of()))
                .isInstanceOf(ToolRefusal.class);
    }

    @Test
    void refusesPlainHttpEvenToAListedHost() {
        assertThatThrownBy(() -> http.get("http://api.example.com/x", Map.of()))
                .isInstanceOf(ToolRefusal.class)
                .hasMessageContaining("https");
    }

    @Test
    void refusesLoopbackPrivateAndCloudMetadataAddresses() {
        HttpSupport anyHost = HttpSupport.forHosts(TIMEOUT, 1024, "127.0.0.1", "10.0.0.5", "169.254.169.254");

        assertThatThrownBy(() -> anyHost.get("https://127.0.0.1/x", Map.of())).isInstanceOf(ToolRefusal.class);
        assertThatThrownBy(() -> anyHost.get("https://10.0.0.5/x", Map.of())).isInstanceOf(ToolRefusal.class);
        assertThatThrownBy(() -> anyHost.get("https://169.254.169.254/latest/meta-data", Map.of()))
                .isInstanceOf(ToolRefusal.class);
    }

    @Test
    void refusesCredentialsInTheUrl() {
        assertThatThrownBy(() -> http.get("https://user:pw@api.example.com/x", Map.of()))
                .isInstanceOf(ToolRefusal.class)
                .hasMessageContaining("user name or password");
    }

    @Test
    void needsAtLeastOneHostBecauseNoneWouldMeanEvery() {
        assertThatThrownBy(() -> HttpSupport.forHosts(TIMEOUT, 1024))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("at least one host");
    }

    @Test
    void takesHostNamesNotUrls() {
        assertThatThrownBy(() -> HttpSupport.forHosts(TIMEOUT, 1024, "https://api.example.com"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("host name");
        assertThatThrownBy(() -> HttpSupport.forHosts(TIMEOUT, 1024, "api.example.com:8443"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> HttpSupport.forHosts(TIMEOUT, 1024, " "))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> HttpSupport.forHosts(TIMEOUT, 1024, (String) null))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void checksItsLimits() {
        assertThatThrownBy(() -> HttpSupport.forHosts(Duration.ZERO, 1024, "api.example.com"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("timeout");
        assertThatThrownBy(() -> HttpSupport.forHosts(TIMEOUT, 0, "api.example.com"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("maxBytes");
        assertThat(http.maxBytes()).isEqualTo(1024);
    }

    @Test
    void aMalformedUrlIsAClearError() {
        assertThatThrownBy(() -> http.get("not a url", Map.of()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("not a valid URL");
    }

    @Test
    void getSendsTheHeadersAndReturnsTheReply() throws IOException, InterruptedException {
        try (MockWebServer server = new MockWebServer()) {
            server.start();
            server.enqueue(new MockResponse().setBody("{\"ok\":true}"));
            HttpSupport local =
                    new HttpSupport(
                            new NetPolicy(
                                    new NetPolicy.Rules(true, false, Set.of(), false),
                                    NetPolicy.Resolver.SYSTEM,
                                    "localhost"),
                            new RecordingEffects(),
                            TIMEOUT,
                            1024,
                            0);

            HttpSupport.Reply reply =
                    local.get(server.url("/v1/thing").toString(), Map.of("Accept", "application/json"));

            assertThat(reply.success()).isTrue();
            assertThat(reply.bodyText()).isEqualTo("{\"ok\":true}");
            RecordedRequest sent = server.takeRequest();
            assertThat(sent.getMethod()).isEqualTo("GET");
            assertThat(sent.getHeader("Accept")).isEqualTo("application/json");
        }
    }
}
