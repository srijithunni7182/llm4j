package io.github.llm4j.batch;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Objects;

/**
 * A submitted batch. Its {@link #token()} is a short string that holds the provider's name, the
 * kind, the mode, the provider's batch ids, the time and the item count, and nothing else: no key,
 * no request text and no item id. Store the token anywhere, and resume the batch in another process
 * with {@link #parse} and {@link #withItemIds}.
 *
 * @param provider the provider's name, as {@link BatchProvider#providerName()} gives it
 * @param kind what the batch holds
 * @param mode how it runs
 * @param providerIds one provider batch id per part
 * @param submittedAt when the last part was accepted
 * @param itemCount how many items were submitted
 * @param itemIds the items' ids in submission order, or empty for a handle parsed from a token
 */
public record BatchHandle(
        String provider,
        BatchKind kind,
        BatchMode mode,
        List<String> providerIds,
        Instant submittedAt,
        int itemCount,
        List<String> itemIds) {

    private static final String PREFIX = "llm4j-batch.1.";
    private static final int FIELDS = 6;

    /** Checks the shape and copies the lists. */
    public BatchHandle {
        Objects.requireNonNull(provider, "provider");
        if (provider.isBlank()) throw new IllegalArgumentException("provider cannot be blank");
        Objects.requireNonNull(kind, "kind");
        Objects.requireNonNull(mode, "mode");
        providerIds = List.copyOf(providerIds);
        if (providerIds.isEmpty() || providerIds.stream().anyMatch(String::isBlank)) {
            throw new IllegalArgumentException(
                    "a batch handle needs at least one non-blank provider id");
        }
        Objects.requireNonNull(submittedAt, "submittedAt");
        if (itemCount < 1)
            throw new IllegalArgumentException("itemCount must be at least 1, got " + itemCount);
        itemIds = List.copyOf(itemIds);
        if (!itemIds.isEmpty() && itemIds.size() != itemCount) {
            throw new IllegalArgumentException(
                    "a batch handle of "
                            + itemCount
                            + " items needs "
                            + itemCount
                            + " item ids, got "
                            + itemIds.size());
        }
    }

    /** This handle with its item ids, as a resumed batch needs them to give one result per item. */
    public BatchHandle withItemIds(List<String> ids) {
        if (ids.size() != itemCount) {
            throw new IllegalArgumentException(
                    "this batch has "
                            + itemCount
                            + " items, so it needs "
                            + itemCount
                            + " item ids, got "
                            + ids.size());
        }
        return new BatchHandle(provider, kind, mode, providerIds, submittedAt, itemCount, ids);
    }

    /** The stable string form; holds no key, no request text and no item id. */
    public String token() {
        List<String> ids = new ArrayList<>();
        for (String id : providerIds) ids.add(encode(id));
        return PREFIX
                + String.join(
                        ".",
                        encode(provider),
                        kind.name(),
                        mode.name(),
                        Long.toString(submittedAt.toEpochMilli()),
                        Integer.toString(itemCount),
                        String.join("~", ids));
    }

    /**
     * Reads a token made by {@link #token()}. The handle has no item ids; add them with {@link
     * #withItemIds} before reading results.
     */
    public static BatchHandle parse(String token) {
        Objects.requireNonNull(token, "token");
        try {
            if (!token.startsWith(PREFIX)) throw new IllegalArgumentException("wrong prefix");
            String[] fields = token.substring(PREFIX.length()).split("\\.", -1);
            if (fields.length != FIELDS)
                throw new IllegalArgumentException("wrong number of fields");
            List<String> ids = new ArrayList<>();
            for (String id : fields[5].split("~", -1)) ids.add(decode(id));
            return new BatchHandle(
                    decode(fields[0]),
                    BatchKind.valueOf(fields[1]),
                    BatchMode.valueOf(fields[2]),
                    ids,
                    Instant.ofEpochMilli(Long.parseLong(fields[3])),
                    Integer.parseInt(fields[4]),
                    List.of());
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException(
                    "not a batch handle token (expected one made by BatchHandle.token()): "
                            + e.getMessage(),
                    e);
        }
    }

    /** The provider, kind, mode, provider ids and count; never the item ids. */
    @Override
    public String toString() {
        return "BatchHandle["
                + provider
                + ", "
                + kind
                + ", "
                + mode
                + ", "
                + providerIds
                + ", "
                + itemCount
                + " items]";
    }

    private static String encode(String text) {
        return Base64.getUrlEncoder()
                .withoutPadding()
                .encodeToString(text.getBytes(StandardCharsets.UTF_8));
    }

    private static String decode(String text) {
        return new String(Base64.getUrlDecoder().decode(text), StandardCharsets.UTF_8);
    }
}
