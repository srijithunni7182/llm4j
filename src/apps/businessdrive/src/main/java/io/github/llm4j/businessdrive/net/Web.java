package io.github.llm4j.businessdrive.net;

import java.util.Map;

/**
 * The HTTP BusinessDrive speaks to the outside world through. The application's own is {@link
 * PolicedWeb} (https only, named hosts only, never a private or cloud-metadata address); tests hand
 * in a fake.
 */
public interface Web {

    /** A reply, whatever its status. */
    record Response(int status, String body) {
        /** Whether the status is 2xx. */
        public boolean ok() {
            return status >= 200 && status < 300;
        }
    }

    /** A GET, which is safe to retry. */
    Response get(String url, Map<String, String> headers);

    /**
     * A POST, never retried once it may have been delivered.
     *
     * @throws io.github.llm4j.tools.UnknownOutcomeException when it may have been delivered but no
     *     complete answer came back: the caller must report it as possibly sent, never send it again
     */
    Response post(String url, Map<String, String> headers, String contentType, String body);
}
