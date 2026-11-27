package io.github.llm4j.examples.tinker;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class TinkerServerTest {

    /** A robot that echoes, or fails on request. */
    static final class FakeRobot implements Robot {
        final List<String> heard = new ArrayList<>();
        boolean broken;

        @Override
        public Tinker.Reply talk(String said) {
            if (broken) throw new IllegalStateException("gyroscope jammed");
            heard.add(said);
            return new Tinker.Reply(Mood.CURIOUS, "You said " + said, List.of("weather"), new byte[] {7});
        }

        @Override
        public Tinker.Reply radio() {
            return new Tinker.Reply(Mood.PROUD, "This is the Orbit Report.", List.of("dad_joke"), new byte[0]);
        }
    }

    private final FakeRobot robot = new FakeRobot();
    private final HttpClient http = HttpClient.newBuilder().proxy(HttpClient.Builder.NO_PROXY).build();
    private final ObjectMapper json = new ObjectMapper();
    private TinkerServer server;

    @BeforeEach
    void start() throws Exception {
        server = new TinkerServer(robot, "127.0.0.1", 0);
        server.start();
    }

    @AfterEach
    void stop() {
        server.close();
    }

    private HttpResponse<String> send(String method, String path, String body) throws Exception {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + server.port() + path));
        request.method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body));
        return http.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    @Test
    void servesTheFace() throws Exception {
        HttpResponse<String> page = send("GET", "/", null);

        assertThat(page.statusCode()).isEqualTo(200);
        assertThat(page.headers().firstValue("content-type")).hasValue("text/html; charset=utf-8");
        assertThat(page.body()).contains("<title>Tinker</title>", "/api/talk");
    }

    @Test
    void anyOtherPageIsNotFound() throws Exception {
        assertThat(send("GET", "/secrets.sh", null).statusCode()).isEqualTo(404);
    }

    @Test
    void talkingReturnsMoodWordsSensesAndAudio() throws Exception {
        HttpResponse<String> reply = send("POST", "/api/talk", "{\"text\":\"hello\"}");

        assertThat(reply.statusCode()).isEqualTo(200);
        JsonNode body = json.readTree(reply.body());
        assertThat(body.path("mood").asText()).isEqualTo("curious");
        assertThat(body.path("words").asText()).isEqualTo("You said hello");
        assertThat(body.path("senses").get(0).asText()).isEqualTo("weather");
        assertThat(body.path("audio").asText()).isEqualTo("Bw==");
        assertThat(robot.heard).containsExactly("hello");
    }

    @Test
    void theRadioRecordsAnEpisode() throws Exception {
        JsonNode body = json.readTree(send("POST", "/api/radio", "{}").body());

        assertThat(body.path("mood").asText()).isEqualTo("proud");
        assertThat(body.path("audio").asText()).isEmpty();
    }

    @Test
    void silenceIsABadRequest() throws Exception {
        assertThat(send("POST", "/api/talk", "{\"text\":\"  \"}").statusCode()).isEqualTo(400);
        assertThat(send("POST", "/api/talk", "not json").statusCode()).isEqualTo(400);
        assertThat(robot.heard).isEmpty();
    }

    @Test
    void anOversizedRequestIsRefusedBeforeTheRobotHearsIt() throws Exception {
        String huge = "{\"text\":\"" + "a".repeat(TinkerServer.MAX_REQUEST_BYTES) + "\"}";

        assertThat(send("POST", "/api/talk", huge).statusCode()).isEqualTo(400);
        assertThat(robot.heard).isEmpty();
    }

    @Test
    void talkingNeedsAPost() throws Exception {
        HttpResponse<String> reply = send("GET", "/api/talk", null);

        assertThat(reply.statusCode()).isEqualTo(405);
        assertThat(reply.headers().firstValue("allow")).hasValue("POST");
    }

    @Test
    void aBrokenRobotIsABadGatewayWithAReadableMessage() throws Exception {
        robot.broken = true;

        HttpResponse<String> reply = send("POST", "/api/talk", "{\"text\":\"hi\"}");

        assertThat(reply.statusCode()).isEqualTo(502);
        assertThat(json.readTree(reply.body()).path("error").asText()).contains("gyroscope jammed");
    }
}
