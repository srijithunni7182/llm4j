package io.github.llm4j.examples.tinker;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.Executors;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Tinker's face: the JDK's HTTP server, serving one page and two JSON routes.
 *
 * <ul>
 *   <li>{@code GET /} the face (an animated robot that lip-syncs to its own voice)
 *   <li>{@code POST /api/talk} {@code {"text": "..."}} answers with mood, words, senses and MP3
 *   <li>{@code POST /api/radio} records an episode of the Orbit Report
 * </ul>
 *
 * It binds to loopback unless told otherwise: whoever can reach it spends the owner's API credit.
 */
final class TinkerServer implements AutoCloseable {

    static final int MAX_REQUEST_BYTES = 8 * 1024;
    private static final Logger LOG = Logger.getLogger(TinkerServer.class.getName());
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final int THREADS = 4;

    private final HttpServer server;
    private final Robot robot;
    private final byte[] page;

    TinkerServer(Robot robot, String host, int port) throws IOException {
        this.robot = Objects.requireNonNull(robot, "robot");
        this.page = loadPage();
        this.server = HttpServer.create(new InetSocketAddress(host, port), 0);
        server.createContext("/", this::face);
        server.createContext("/api/talk", this::talk);
        server.createContext("/api/radio", this::radio);
        server.setExecutor(Executors.newFixedThreadPool(THREADS));
    }

    void start() {
        server.start();
    }

    int port() {
        return server.getAddress().getPort();
    }

    @Override
    public void close() {
        server.stop(0);
        ((java.util.concurrent.ExecutorService) server.getExecutor()).shutdownNow();
    }

    private void face(HttpExchange exchange) throws IOException {
        try (exchange) {
            if (!"GET".equals(exchange.getRequestMethod()) || !"/".equals(exchange.getRequestURI().getPath())) {
                send(exchange, 404, "text/plain", "not here".getBytes(StandardCharsets.UTF_8));
                return;
            }
            send(exchange, 200, "text/html; charset=utf-8", page);
        }
    }

    private void talk(HttpExchange exchange) throws IOException {
        try (exchange) {
            if (!postOnly(exchange)) return;
            JsonNode body;
            try {
                body = JSON.readTree(readBounded(exchange.getRequestBody()));
            } catch (IOException e) {
                sendError(exchange, 400, "send JSON like {\"text\": \"hello\"}, under 8 KB");
                return;
            }
            String text = body == null ? "" : body.path("text").asText("");
            if (text.isBlank()) {
                sendError(exchange, 400, "say something: {\"text\": \"hello\"}");
                return;
            }
            answer(exchange, () -> robot.talk(text));
        }
    }

    private void radio(HttpExchange exchange) throws IOException {
        try (exchange) {
            if (!postOnly(exchange)) return;
            answer(exchange, robot::radio);
        }
    }

    private void answer(HttpExchange exchange, java.util.function.Supplier<Tinker.Reply> work)
            throws IOException {
        Tinker.Reply reply;
        try {
            reply = work.get();
        } catch (RuntimeException e) {
            LOG.log(Level.WARNING, "Tinker could not answer", e);
            sendError(exchange, 502, "Tinker's circuits fizzled: " + e.getMessage());
            return;
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("mood", reply.mood().tag());
        out.put("words", reply.words());
        out.put("senses", reply.senses());
        out.put("audio", Base64.getEncoder().encodeToString(reply.audio()));
        send(exchange, 200, "application/json", JSON.writeValueAsBytes(out));
    }

    private static boolean postOnly(HttpExchange exchange) throws IOException {
        if ("POST".equals(exchange.getRequestMethod())) return true;
        exchange.getResponseHeaders().set("Allow", "POST");
        sendError(exchange, 405, "use POST");
        return false;
    }

    static byte[] readBounded(InputStream in) throws IOException {
        byte[] bytes = in.readNBytes(MAX_REQUEST_BYTES + 1);
        if (bytes.length > MAX_REQUEST_BYTES) throw new IOException("request too large");
        return bytes;
    }

    private static void sendError(HttpExchange exchange, int status, String message) throws IOException {
        send(exchange, status, "application/json", JSON.writeValueAsBytes(Map.of("error", message)));
    }

    private static void send(HttpExchange exchange, int status, String type, byte[] body) throws IOException {
        exchange.getResponseHeaders().set("Content-Type", type);
        exchange.getResponseHeaders().set("X-Content-Type-Options", "nosniff");
        exchange.sendResponseHeaders(status, body.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(body);
        }
    }

    private static byte[] loadPage() throws IOException {
        try (InputStream in = TinkerServer.class.getResourceAsStream("/tinker/index.html")) {
            if (in == null) throw new IOException("the face page is missing from the jar");
            return in.readAllBytes();
        }
    }
}
