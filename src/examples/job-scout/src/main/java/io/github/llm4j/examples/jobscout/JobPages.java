package io.github.llm4j.examples.jobscout;

import java.util.Optional;

/**
 * Reads a job page. The example reads {@link SampleWorld}; a real one would fetch the page over HTTP (only from
 * hosts you trust) and pull the opening out of it.
 */
public interface JobPages {

    /** The opening at this address, or empty when there is none. */
    Optional<Opening> open(String url);
}
