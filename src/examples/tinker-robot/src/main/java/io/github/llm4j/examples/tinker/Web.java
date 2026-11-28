package io.github.llm4j.examples.tinker;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.Objects;

/**
 * Tinker's only way out to the network. Every sense, the voice and the MCP connection go through
 * one of these, so the outbound rules live in one place ({@link PolicedWeb}) and tests swap in a
 * fake.
 */
interface Web {

    /** A reply: its status, lower-cased headers and body. */
    record Reply(int status, Map<String, String> headers, byte[] body) {
        public Reply {
            headers = Map.copyOf(headers);
            body = body.clone();
        }

        boolean ok() {
            return status >= 200 && status < 300;
        }

        String text() {
            return new String(body, StandardCharsets.UTF_8);
        }

        String header(String name) {
            return headers.get(name.toLowerCase(java.util.Locale.ROOT));
        }
    }

    /** Fetches {@code url} with a GET. */
    Reply get(String url, Map<String, String> headers) throws IOException;

    /** Sends {@code body} to {@code url} with a POST. */
    Reply post(String url, Map<String, String> headers, byte[] body) throws IOException;

    /** Fetches {@code url} and fails with a readable message unless the status is 2xx. */
    default String getText(String url, Map<String, String> headers) throws IOException {
        Objects.requireNonNull(url, "url");
        Reply reply = get(url, headers);
        if (!reply.ok()) {
            throw new IOException(
                    "the service at " + java.net.URI.create(url).getHost() + " said HTTP " + reply.status());
        }
        return reply.text();
    }
}
