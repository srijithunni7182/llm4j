package io.github.llm4j.batch;

import io.github.llm4j.model.LLMResponse;
import java.util.Arrays;
import java.util.Objects;

/**
 * The answer for one item. A batch gives exactly one result per submitted item, whatever the
 * provider does: an item it never answered is {@link Expired} (or {@link Cancelled} after a
 * cancel).
 */
public sealed interface BatchResult {

    /** The id of the item this answers. */
    String id();

    /**
     * A chat item's answer.
     *
     * @param id the item's id
     * @param response the provider's response, as {@code chat} would have returned it
     */
    record Succeeded(String id, LLMResponse response) implements BatchResult {
        /** Checks both parts. */
        public Succeeded {
            Objects.requireNonNull(id, "id");
            Objects.requireNonNull(response, "response");
        }
    }

    /**
     * An embedding item's vector. The vector is copied when stored and when read, so a caller can
     * never change a result another caller sees.
     *
     * @param id the item's id
     * @param vector the embedding
     */
    record Embedded(String id, float[] vector) implements BatchResult {
        /** Checks both parts and copies the vector. */
        public Embedded {
            Objects.requireNonNull(id, "id");
            vector = Objects.requireNonNull(vector, "vector").clone();
        }

        /** A copy of the vector. */
        @Override
        public float[] vector() {
            return vector.clone();
        }

        @Override
        public boolean equals(Object o) {
            return o instanceof Embedded e && id.equals(e.id) && Arrays.equals(vector, e.vector);
        }

        @Override
        public int hashCode() {
            return 31 * id.hashCode() + Arrays.hashCode(vector);
        }

        /** The id and the vector's size, not its values. */
        @Override
        public String toString() {
            return "Embedded[" + id + ", " + vector.length + " dimensions]";
        }
    }

    /**
     * An item the provider or the call refused or failed.
     *
     * @param id the item's id
     * @param error why
     */
    record Failed(String id, BatchError error) implements BatchResult {
        /** Checks both parts. */
        public Failed {
            Objects.requireNonNull(id, "id");
            Objects.requireNonNull(error, "error");
        }
    }

    /**
     * An item that did not run within the provider's window, or that the provider never answered.
     *
     * @param id the item's id
     */
    record Expired(String id) implements BatchResult {
        /** Checks the id. */
        public Expired {
            Objects.requireNonNull(id, "id");
        }
    }

    /**
     * An item that had not run when the batch was cancelled.
     *
     * @param id the item's id
     */
    record Cancelled(String id) implements BatchResult {
        /** Checks the id. */
        public Cancelled {
            Objects.requireNonNull(id, "id");
        }
    }
}
