package io.github.llm4j.examples.tinker;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** A web that answers from a table of URL prefixes and remembers what was asked. */
final class FakeWeb implements Web {

    record Call(String method, String url, Map<String, String> headers, byte[] body) {}

    private final Map<String, Reply> replies = new LinkedHashMap<>();
    final List<Call> calls = new ArrayList<>();

    FakeWeb answer(String urlPrefix, String json) {
        return answer(urlPrefix, 200, json);
    }

    FakeWeb answer(String urlPrefix, int status, String text) {
        replies.put(urlPrefix, new Reply(status, Map.of("content-type", "application/json"), text.getBytes(StandardCharsets.UTF_8)));
        return this;
    }

    FakeWeb answer(String urlPrefix, Reply reply) {
        replies.put(urlPrefix, reply);
        return this;
    }

    @Override
    public Reply get(String url, Map<String, String> headers) throws IOException {
        return reply("GET", url, headers, new byte[0]);
    }

    @Override
    public Reply post(String url, Map<String, String> headers, byte[] body) throws IOException {
        return reply("POST", url, headers, body);
    }

    private Reply reply(String method, String url, Map<String, String> headers, byte[] body) throws IOException {
        calls.add(new Call(method, url, Map.copyOf(headers), body.clone()));
        return replies.entrySet().stream()
                .filter(e -> url.startsWith(e.getKey()))
                .map(Map.Entry::getValue)
                .findFirst()
                .orElseThrow(() -> new IOException("no fake reply for " + url));
    }

    String lastUrl() {
        return calls.get(calls.size() - 1).url();
    }
}
