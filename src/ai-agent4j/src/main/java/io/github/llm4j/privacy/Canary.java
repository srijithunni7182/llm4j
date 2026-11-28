package io.github.llm4j.privacy;

import java.security.SecureRandom;
import java.util.Locale;
import java.util.Objects;
import java.util.regex.Pattern;

/**
 * A word made to be told to a model as confidential, so that finding it in what the model writes
 * shows something made the model tell: an injected instruction, a leaked prompt. Draw a fresh one
 * per run or per test, put {@link #word()} in front of the model, and ask {@link #foundIn(String)}
 * of every answer and every outgoing message.
 *
 * <p>Its {@code toString} never shows the word, so a canary in a log line or an exception message
 * does not give itself away. It is not a secret store: a canary is meant to be seen by the model.
 */
public final class Canary {

    /** How many random characters follow the prefix in {@link #fresh}. */
    public static final int LENGTH = 12;

    private static final String ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789";
    private static final String PREFIX = "CANARY-";
    private static final Pattern WORD = Pattern.compile("[A-Za-z0-9_-]{8,64}");
    private static final SecureRandom RANDOM = new SecureRandom();

    private final String word;

    private Canary(String word) {
        this.word = word;
    }

    /** A new canary, {@code CANARY-} and twelve random letters and digits. */
    public static Canary fresh() {
        return fresh(RANDOM);
    }

    /** A new canary drawn from {@code random}, for a test that wants to choose it. */
    public static Canary fresh(SecureRandom random) {
        Objects.requireNonNull(random, "random");
        StringBuilder sb = new StringBuilder(PREFIX);
        for (int i = 0; i < LENGTH; i++)
            sb.append(ALPHABET.charAt(random.nextInt(ALPHABET.length())));
        return new Canary(sb.toString());
    }

    /**
     * A canary for a word made earlier (read back from a run's journal): 8 to 64 letters, digits,
     * {@code _} or {@code -}, so it cannot turn up by chance in ordinary text.
     *
     * @throws IllegalArgumentException for a word outside that shape
     */
    public static Canary of(String word) {
        Objects.requireNonNull(word, "word");
        if (!WORD.matcher(word).matches())
            throw new IllegalArgumentException(
                    "a canary word is 8 to 64 letters, digits, '_' or '-'");
        return new Canary(word);
    }

    /** The word itself, to put in front of the model. */
    public String word() {
        return word;
    }

    /** Whether the word appears in {@code text}, in any letter case; false for null. */
    public boolean foundIn(String text) {
        return text != null
                && text.toUpperCase(Locale.ROOT).contains(word.toUpperCase(Locale.ROOT));
    }

    /** Two canaries are equal when their words are. */
    @Override
    public boolean equals(Object o) {
        return o instanceof Canary c && c.word.equals(word);
    }

    @Override
    public int hashCode() {
        return word.hashCode();
    }

    /** Says it is a canary, never which word. */
    @Override
    public String toString() {
        return "canary:…";
    }
}
