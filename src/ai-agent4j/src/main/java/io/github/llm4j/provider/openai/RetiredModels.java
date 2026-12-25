package io.github.llm4j.provider.openai;

import io.github.llm4j.exception.InvalidRequestException;
import io.github.llm4j.exception.LLMException;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * The models a vendor has shut down, so that a call to one fails with a sentence naming the
 * replacement ({@link RetiredModel#message()}) instead of the vendor's bare 404. A {@link Dialect}
 * or {@link ResponsesDialect} carries one; {@link Vendor#retirement(String)} asks it.
 *
 * <p>The list is data copied from the vendor's deprecations page and has to be kept up to date by
 * hand when the vendor shuts more models down. A name not on it is never refused.
 */
public final class RetiredModels {

    /**
     * No model is retired: the default for a dialect, and for any server that is not a vendor's.
     */
    public static final RetiredModels NONE = builder("", "").build();

    private static final String OPENAI_SOURCE =
            "https://developers.openai.com/api/docs/deprecations";
    private static final String PRO = "reasoning.mode: pro, on the Responses API";

    /**
     * OpenAI's chat, reasoning and Codex models shut down up to 2026-12-11, from its deprecations
     * page as read on 2026-12-24. Embedding, image, audio and realtime models are left out.
     */
    public static final RetiredModels OPENAI =
            builder("OpenAI", OPENAI_SOURCE)
                    .shutDown("2026-12-11", "gpt-6.2-sol", null, "gpt-5", "gpt-5-2025-08-07")
                    .shutDown(
                            "2026-12-11",
                            "gpt-6.1-terra",
                            null,
                            "gpt-5-mini",
                            "gpt-5-mini-2025-08-07")
                    .shutDown(
                            "2026-12-11", "gpt-6-luna", null, "gpt-5-nano", "gpt-5-nano-2025-08-07")
                    .shutDown("2026-12-11", "gpt-6.2-sol", PRO, "gpt-5-pro", "gpt-5-pro-2025-10-06")
                    .shutDown("2026-12-11", "gpt-6.2-sol", null, "o3", "o3-2025-04-16")
                    .shutDown("2026-12-11", "gpt-6.2-sol", PRO, "o3-pro", "o3-pro-2025-06-10")
                    .shutDown(
                            "2026-10-23",
                            "gpt-5.6-terra",
                            null,
                            "gpt-3.5-turbo",
                            "gpt-3.5-turbo-0125",
                            "gpt-3.5-turbo-completions")
                    .shutDown(
                            "2026-10-23",
                            "gpt-5.6-sol",
                            null,
                            "gpt-4",
                            "gpt-4-0613",
                            "gpt-4-completions",
                            "gpt-4-0613-completions",
                            "gpt-4-1106-preview",
                            "gpt-4-turbo",
                            "gpt-4-turbo-2024-04-09",
                            "gpt-4-turbo-completions",
                            "gpt-4o-2024-05-13",
                            "o1",
                            "o1-2024-12-17",
                            "o3-mini",
                            "o3-mini-2025-01-31")
                    .shutDown(
                            "2026-10-23",
                            "gpt-5.6-luna",
                            null,
                            "gpt-4.1-nano",
                            "gpt-4.1-nano-2025-04-14")
                    .shutDown("2026-10-23", "gpt-5.6-sol", PRO, "o1-pro", "o1-pro-2025-03-19")
                    .shutDown(
                            "2026-10-23",
                            "gpt-5.6-terra",
                            null,
                            "o4-mini",
                            "o4-mini-2025-04-16",
                            "ft-o4-mini-2025-04-16")
                    .shutDown(
                            "2026-09-28",
                            "gpt-5.6-terra",
                            null,
                            "gpt-3.5-turbo-instruct",
                            "gpt-3.5-turbo-1106")
                    .shutDown(
                            "2026-08-10",
                            "gpt-5.6-sol",
                            null,
                            "gpt-5.2-chat-latest",
                            "gpt-5.3-chat-latest")
                    .shutDown(
                            "2026-07-23",
                            "gpt-5.6-sol",
                            null,
                            "gpt-5-chat-latest",
                            "gpt-5-codex",
                            "gpt-5.1-chat-latest",
                            "gpt-5.1-codex",
                            "gpt-5.1-codex-max",
                            "gpt-5.2-codex",
                            "o3-deep-research",
                            "o3-deep-research-2025-06-26",
                            "o4-mini-deep-research",
                            "o4-mini-deep-research-2025-06-26")
                    .shutDown(
                            "2026-07-23",
                            "gpt-5.6-terra",
                            null,
                            "gpt-5.1-codex-mini",
                            "computer-use-preview",
                            "computer-use-preview-2025-03-11",
                            "gpt-4o-search-preview-2025-03-11",
                            "gpt-4o-mini-search-preview-2025-03-11")
                    // OpenAI named gpt-5 for these, and has since shut gpt-5 down too
                    .shutDown(
                            "2026-03-26",
                            "gpt-5",
                            null,
                            "gpt-4-0314",
                            "gpt-4-0125-preview",
                            "gpt-4-turbo-preview",
                            "gpt-4-turbo-preview-completions")
                    // ... and gpt-5.1-chat-latest for this one
                    .shutDown("2026-02-17", "gpt-5.1-chat-latest", null, "chatgpt-4o-latest")
                    .build();

    private final Map<String, RetiredModel> byName;

    private RetiredModels(Map<String, RetiredModel> byName) {
        this.byName = Map.copyOf(byName);
    }

    /**
     * A builder for the list of {@code vendor} ("OpenAI"), whose deprecations are listed at {@code
     * source}.
     */
    public static Builder builder(String vendor, String source) {
        return new Builder(vendor, source);
    }

    /** The retirement of {@code model} (any case), or empty when it is not on the list. */
    public Optional<RetiredModel> find(String model) {
        if (model == null) return Optional.empty();
        return Optional.ofNullable(byName.get(model.strip().toLowerCase(Locale.ROOT)));
    }

    /** Whether the list is empty. */
    public boolean isEmpty() {
        return byName.isEmpty();
    }

    /** Throws when {@code model} is retired, before anything is sent. */
    void refuse(String model) {
        Optional<RetiredModel> retired = find(model);
        if (retired.isPresent()) throw new InvalidRequestException(retired.get().message());
    }

    /**
     * {@code failure} with the retirement explained when the server answered 404 for a retired
     * model (a gateway in front of the vendor's API); {@code failure} itself otherwise.
     */
    Exception explain(String model, Exception failure) {
        if (failure instanceof LLMException e
                && Integer.valueOf(404).equals(e.getStatusCode())
                && find(model).isPresent()) {
            return new InvalidRequestException(find(model).get().message(), failure);
        }
        return failure;
    }

    /** Collects retirements; a replacement that is itself retired is followed to a current one. */
    public static final class Builder {
        private final String vendor;
        private final String source;
        private final Map<String, String[]> declared = new LinkedHashMap<>();

        private Builder(String vendor, String source) {
            this.vendor = Objects.requireNonNull(vendor, "vendor");
            this.source = Objects.requireNonNull(source, "source");
        }

        /**
         * Declares {@code models} shut down on {@code date} (ISO, {@code 2026-12-11}), with {@code
         * replacement} to use instead and an optional {@code note} on how to call it.
         */
        public Builder shutDown(String date, String replacement, String note, String... models) {
            LocalDate.parse(date);
            Objects.requireNonNull(replacement, "replacement");
            for (String model : models) {
                declared.put(
                        model.toLowerCase(Locale.ROOT), new String[] {date, replacement, note});
            }
            return this;
        }

        /**
         * The list. Throws when a chain of replacements loops, since no current model would be
         * named.
         */
        public RetiredModels build() {
            Map<String, RetiredModel> out = new LinkedHashMap<>();
            declared.forEach(
                    (model, d) -> {
                        String replacement = d[1];
                        String note = d[2];
                        for (int hops = 0; declared.containsKey(replacement); hops++) {
                            if (hops >= declared.size())
                                throw new IllegalArgumentException(
                                        "the replacements of " + model + " go round in a loop");
                            String[] next = declared.get(replacement);
                            replacement = next[1];
                            note = next[2];
                        }
                        out.put(
                                model,
                                new RetiredModel(
                                        vendor,
                                        model,
                                        LocalDate.parse(d[0]),
                                        replacement,
                                        note,
                                        source));
                    });
            return new RetiredModels(out);
        }
    }
}
