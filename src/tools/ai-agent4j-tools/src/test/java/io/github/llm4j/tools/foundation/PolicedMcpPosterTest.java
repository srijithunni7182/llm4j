package io.github.llm4j.tools.foundation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.llm4j.mcp.McpClient;
import io.github.llm4j.mcp.McpHttpPoster;
import io.github.llm4j.mcp.McpHttpTransport;
import io.github.llm4j.tools.PolicedMcpPoster;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** {@link PolicedMcpPoster}: a remote MCP server's POSTs, under the network policy. */
class PolicedMcpPosterTest {

    private static final Duration TIMEOUT = Duration.ofSeconds(5);
    private MockWebServer server;
    private String url;

    @BeforeEach
    void start() throws IOException {
        server = new MockWebServer();
        server.start();
        url = server.url("/mcp").toString().replace("127.0.0.1", "localhost");
    }

    @AfterEach
    void stop() throws IOException {
        server.shutdown();
    }

    @Test
    void postsTheBodyAndReturnsStatusLowerCasedHeadersAndBody() throws Exception {
        server.enqueue(
                new MockResponse()
                        .setHeader("Content-Type", "application/json")
                        .setHeader("Mcp-Session-Id", "abc")
                        .setBody("{\"jsonrpc\":\"2.0\",\"id\":1,\"result\":{}}"));

        McpHttpPoster.Reply reply =
                PolicedMcpPoster.forServer(url, TIMEOUT)
                        .post(url, Map.of("Accept", "application/json"), "{\"x\":1}".getBytes(StandardCharsets.UTF_8));

        assertThat(reply.status()).isEqualTo(200);
        assertThat(reply.header("mcp-session-id")).isEqualTo("abc");
        assertThat(new String(reply.body(), StandardCharsets.UTF_8)).contains("\"result\"");
        RecordedRequest sent = server.takeRequest();
        assertThat(sent.getMethod()).isEqualTo("POST");
        assertThat(sent.getHeader("Accept")).isEqualTo("application/json");
        assertThat(sent.getHeader("Content-Type")).startsWith("application/json");
        assertThat(sent.getBody().readUtf8()).isEqualTo("{\"x\":1}");
    }

    @Test
    void anErrorStatusIsAReplyForTheTransportToRead() throws Exception {
        server.enqueue(new MockResponse().setResponseCode(401).setBody("no"));

        McpHttpPoster.Reply reply = PolicedMcpPoster.forServer(url, TIMEOUT).post(url, Map.of(), new byte[0]);

        assertThat(reply.status()).isEqualTo(401);
    }

    @Test
    void refusesToPostAnywhereButItsServer() {
        PolicedMcpPoster poster = PolicedMcpPoster.forServer(url, TIMEOUT);

        assertThatThrownBy(() -> poster.post("https://elsewhere.example.com/mcp", Map.of(), new byte[0]))
                .isInstanceOf(IOException.class)
                .hasMessageContaining("elsewhere.example.com");
        assertThat(server.getRequestCount()).isZero();
    }

    @Test
    void aServerBehindAnotherNameMayNotBeAPrivateOrMetadataAddress() {
        PolicedMcpPoster poster = PolicedMcpPoster.forServer("https://169.254.169.254/mcp", TIMEOUT);

        assertThatThrownBy(() -> poster.post("https://169.254.169.254/mcp", Map.of(), new byte[0]))
                .isInstanceOf(IOException.class);
    }

    @Test
    void aRemoteServerMustUseHttps() {
        PolicedMcpPoster poster = PolicedMcpPoster.forServer("http://mcp.example.com/mcp", TIMEOUT);

        assertThatThrownBy(() -> poster.post("http://mcp.example.com/mcp", Map.of(), new byte[0]))
                .isInstanceOf(IOException.class)
                .hasMessageContaining("https");
    }

    @Test
    void aReplyCutAtTheCapIsRefusedNotHandedOnHalfRead() {
        server.enqueue(new MockResponse().setBody("x".repeat(64)));
        PolicedMcpPoster poster =
                new PolicedMcpPoster(url, TIMEOUT, io.github.llm4j.agent.tool.EffectContext.noop(), 16);

        assertThatThrownBy(() -> poster.post(url, Map.of(), new byte[0]))
                .isInstanceOf(IOException.class)
                .hasMessageContaining("larger than 16 bytes");
    }

    @Test
    void aBadAddressIsAClearError() {
        assertThatThrownBy(() -> PolicedMcpPoster.forServer("not a url", TIMEOUT))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("not a valid address");
    }

    @Test
    void anMcpClientTalksToAServerThroughIt() throws Exception {
        server.setDispatcher(
                new okhttp3.mockwebserver.Dispatcher() {
                    @Override
                    public MockResponse dispatch(RecordedRequest request) {
                        String body = request.getBody().readUtf8();
                        MockResponse json = new MockResponse().setHeader("Content-Type", "application/json");
                        if (body.contains("\"initialize\""))
                            return json.setBody(
                                    "{\"jsonrpc\":\"2.0\",\"id\":" + id(body) + ",\"result\":{\"protocolVersion\":"
                                            + "\"2025-11-25\",\"capabilities\":{},\"serverInfo\":{\"name\":\"t\",\"version\":\"1\"}}}");
                        if (body.contains("\"tools/list\""))
                            return json.setBody(
                                    "{\"jsonrpc\":\"2.0\",\"id\":" + id(body) + ",\"result\":{\"tools\":[{\"name\":\"echo\","
                                            + "\"description\":\"says it back\",\"inputSchema\":{\"type\":\"object\"}}]}}");
                        if (body.contains("notifications/")) return new MockResponse().setResponseCode(202);
                        return new MockResponse().setResponseCode(400).setBody("{\"error\":\"unknown\"}");
                    }
                });

        McpClient client =
                new McpClient(new McpHttpTransport(url, PolicedMcpPoster.forServer(url, TIMEOUT), null), TIMEOUT);
        try {
            client.initialize();
            List<Map<String, Object>> tools = client.listTools();

            assertThat(tools).extracting(t -> t.get("name")).containsExactly("echo");
        } finally {
            client.close();
        }
    }

    private static String id(String body) {
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("\"id\"\\s*:\\s*(\"[^\"]*\"|\\d+)").matcher(body);
        return m.find() ? m.group(1) : "null";
    }
}
