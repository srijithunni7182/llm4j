package io.github.llm4j.businessdrive.channels;

import java.util.Map;
import java.util.Objects;

/** Sends one email. An implementation never retries a message whose delivery is unknown. */
public interface Mailer {

    /**
     * One message, as plain text.
     *
     * @param headers extra headers, such as {@code List-Unsubscribe}
     */
    record Mail(String from, String to, String subject, String text, Map<String, String> headers) {
        /** Checks nothing is missing and copies the headers. */
        public Mail {
            Objects.requireNonNull(from, "from");
            Objects.requireNonNull(to, "to");
            Objects.requireNonNull(subject, "subject");
            Objects.requireNonNull(text, "text");
            headers = Map.copyOf(headers);
        }
    }

    /**
     * Sends {@code mail}.
     *
     * @throws Channel.PublishFailed when the provider refused it: it was not sent
     * @throws io.github.llm4j.tools.UnknownOutcomeException when it may have been sent
     */
    void send(Mail mail);
}
