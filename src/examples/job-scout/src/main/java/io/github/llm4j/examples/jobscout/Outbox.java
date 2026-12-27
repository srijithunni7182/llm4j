package io.github.llm4j.examples.jobscout;

import java.util.List;

/**
 * Where applications go. The example's {@link FileOutbox} writes each one to a file and sends nothing. To send for
 * real, implement this over your mail provider's API (or SMTP) and pass it to {@link Scout}; nothing else changes.
 * An implementation must send at most once per key: the runtime hands the same key to a retry or a resume.
 */
public interface Outbox {

    /** One application as it went out. */
    record Sent(String reference, String key, String at, String to, String subject, String body, String resume) {}

    /**
     * Sends an application, or returns the one already sent with this key.
     *
     * @param key the step's idempotency key
     * @param resume the path of the resume to attach
     */
    Sent send(String key, String to, String subject, String body, String resume);

    /** Everything sent, oldest first. */
    List<Sent> sent();
}
