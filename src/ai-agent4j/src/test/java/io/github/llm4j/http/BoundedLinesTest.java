package io.github.llm4j.http;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.llm4j.config.LLMConfig;
import io.github.llm4j.exception.ProviderException;
import okhttp3.Headers;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import org.junit.jupiter.api.Test;

/** R10: a streamed results file is read line by line, and no line may be longer than a limit. */
class BoundedLinesTest {

    @Test
    void linesUpToTheLimitAreReadAndALongerOneIsRefused() throws Exception {
        try (MockWebServer server = new MockWebServer()) {
            server.enqueue(new MockResponse().setBody("abc\r\n\n12345\nlast"));
            server.enqueue(new MockResponse().setBody("ok\n123456\n"));
            server.enqueue(new MockResponse().setBody("x"));
            server.enqueue(new MockResponse().setBody("{}"));
            HttpClientWrapper http = new HttpClientWrapper(LLMConfig.builder().build());
            String url = server.url("/f").toString();

            try (StreamingBody body = http.getStream(url, Headers.of())) {
                assertThat(body.lines(5).toList()).containsExactly("abc", "12345", "last");
            }
            try (StreamingBody body = http.getStream(url, Headers.of())) {
                assertThatThrownBy(() -> body.lines(5).toList())
                        .isInstanceOf(ProviderException.class)
                        .hasMessageContaining("longer than 5");
            }
            try (StreamingBody body = http.getStream(url, Headers.of())) {
                assertThatThrownBy(() -> body.lines(0))
                        .isInstanceOf(IllegalArgumentException.class);
            }
            assertThat(http.delete(url, Headers.of())).isEqualTo("{}");
            assertThat(server.takeRequest().getMethod()).isEqualTo("GET");
            server.takeRequest();
            server.takeRequest();
            assertThat(server.takeRequest().getMethod()).isEqualTo("DELETE");
        }
    }
}
