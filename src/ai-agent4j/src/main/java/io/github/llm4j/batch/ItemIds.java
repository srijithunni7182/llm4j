package io.github.llm4j.batch;

import java.util.Objects;
import java.util.regex.Pattern;

/** The rule for an item id, shared by the item types. */
final class ItemIds {

    private static final Pattern PATTERN = Pattern.compile("[A-Za-z0-9_-]{1,64}");

    private ItemIds() {}

    /** Checks an item id and returns it; the message gives the rule, not the id. */
    static String require(String id) {
        Objects.requireNonNull(id, "id");
        if (!PATTERN.matcher(id).matches()) {
            throw new IllegalArgumentException(
                    "a batch item id must match [A-Za-z0-9_-]{1,64}, got one of length "
                            + id.length());
        }
        return id;
    }
}
