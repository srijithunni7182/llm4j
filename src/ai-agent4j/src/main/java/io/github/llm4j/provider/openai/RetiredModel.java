package io.github.llm4j.provider.openai;

import java.time.LocalDate;
import java.util.Objects;

/**
 * A model its vendor has shut down: the name, the day calls to it stopped working, and the model
 * the vendor names in its place. {@link #message()} is the sentence a caller sees instead of the
 * vendor's bare "model not found".
 *
 * @param vendor how the vendor is named to people ("OpenAI")
 * @param model the model name as it is sent, in lower case ({@code gpt-5-mini})
 * @param shutdown the day the vendor stopped serving it
 * @param replacement the current model to use instead; when the vendor's own suggestion was later
 *     shut down too, the model that replaced that one
 * @param note how to call the replacement when a model name alone is not enough ({@code
 *     reasoning.mode: pro on the Responses API}), or null
 * @param source the page that lists the shutdown
 */
public record RetiredModel(
        String vendor,
        String model,
        LocalDate shutdown,
        String replacement,
        String note,
        String source) {

    /** Checks that every part but the note is present. */
    public RetiredModel {
        Objects.requireNonNull(vendor, "vendor");
        Objects.requireNonNull(model, "model");
        Objects.requireNonNull(shutdown, "shutdown");
        Objects.requireNonNull(replacement, "replacement");
        Objects.requireNonNull(source, "source");
    }

    /**
     * What went wrong and what to do: {@code OpenAI shut down gpt-5-mini on 2026-12-11; use
     * gpt-6.1-terra instead (see https://…)}.
     */
    public String message() {
        return vendor
                + " shut down "
                + model
                + " on "
                + shutdown
                + "; use "
                + replacement
                + (note == null ? "" : " (" + note + ")")
                + " instead (see "
                + source
                + ")";
    }
}
