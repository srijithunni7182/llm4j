package io.github.llm4j.batch.wire;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import okhttp3.mockwebserver.Dispatcher;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;

/** A {@link MockWebServer} that answers by method and path and remembers every request. */
public final class WireServer implements AutoCloseable {

    private final MockWebServer server = new MockWebServer();
    private final List<RecordedRequest> requests = Collections.synchronizedList(new ArrayList<>());
    private final Map<String, Function<RecordedRequest, MockResponse>> routes =
            new ConcurrentHashMap<>();

    public WireServer() throws Exception {
        server.setDispatcher(
                new Dispatcher() {
                    @Override
                    public MockResponse dispatch(RecordedRequest request) {
                        requests.add(request);
                        Function<RecordedRequest, MockResponse> route =
                                routes.get(request.getMethod() + " " + request.getPath());
                        return route != null
                                ? route.apply(request)
                                : new MockResponse()
                                        .setResponseCode(404)
                                        .setBody("{\"error\":\"no route\"}");
                    }
                });
        server.start();
    }

    /** Answers {@code "METHOD /path?query"} with this JSON body. */
    public WireServer route(String methodAndPath, String json) {
        routes.put(
                methodAndPath,
                r ->
                        new MockResponse()
                                .setHeader("Content-Type", "application/json")
                                .setBody(json));
        return this;
    }

    /** Answers {@code "METHOD /path"} with this status and body. */
    public WireServer fail(String methodAndPath, int status, String body) {
        routes.put(methodAndPath, r -> new MockResponse().setResponseCode(status).setBody(body));
        return this;
    }

    /** The URL of a path on this server. */
    public String url(String path) {
        return server.url(path).toString().replaceAll("/+$", "");
    }

    public List<RecordedRequest> requests() {
        return requests;
    }

    /** Every request as {@code "METHOD /path"}. */
    public List<String> paths() {
        return requests.stream().map(r -> r.getMethod() + " " + r.getPath()).toList();
    }

    @Override
    public void close() throws Exception {
        server.shutdown();
    }
}
