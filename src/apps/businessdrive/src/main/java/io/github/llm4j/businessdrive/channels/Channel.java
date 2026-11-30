package io.github.llm4j.businessdrive.channels;

/**
 * A place BusinessDrive publishes to. An implementation makes one post per call and does not
 * retry it: a post whose outcome is unknown is reported as possibly published, never sent again.
 */
public interface Channel {

    /** The channel's name in a workspace: {@code linkedin}, {@code x}, {@code facebook}, {@code blog}. */
    String name();

    /** The most characters a post may have here, link included. Checked in code before a post is sent. */
    int limit();

    /** What a writer is asked for, in a few words. */
    String format();

    /**
     * Publishes {@code text}.
     *
     * @return the platform's id and address for the post (an empty address when it gives none)
     * @throws PublishFailed when the platform refused it: nothing was published
     * @throws io.github.llm4j.tools.UnknownOutcomeException when it may have been published
     */
    Receipt publish(String text);

    /** What a platform answered for a published post. */
    record Receipt(String id, String url) {}

    /** The platform refused a post. Its message names the channel and the status, never a credential. */
    final class PublishFailed extends RuntimeException {
        /** With what the platform said. */
        public PublishFailed(String message) {
            super(message);
        }
    }
}
