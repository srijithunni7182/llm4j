package io.github.llm4j.examples.tinker;

import java.util.Locale;
import java.util.Objects;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * How Tinker feels about what it is saying. The model opens each reply with one of these in
 * brackets, such as {@code [excited]}; the face reads it, and the voice never says it.
 */
enum Mood {
    HAPPY,
    CURIOUS,
    EXCITED,
    THINKING,
    SURPRISED,
    SAD,
    SLEEPY,
    PROUD;

    private static final Pattern LEADING_TAG = Pattern.compile("^\\s*\\[([A-Za-z]+)]\\s*");

    /** The tags, as the prompt lists them: {@code [happy] [curious] ...}. */
    static String vocabulary() {
        StringBuilder out = new StringBuilder();
        for (Mood mood : values()) {
            if (out.length() > 0) out.append(' ');
            out.append('[').append(mood.tag()).append(']');
        }
        return out.toString();
    }

    String tag() {
        return name().toLowerCase(Locale.ROOT);
    }

    /** A reply split into its mood and the words to say. */
    record Spoken(Mood mood, String words) {
        Spoken {
            Objects.requireNonNull(mood, "mood");
            Objects.requireNonNull(words, "words");
        }

        /**
         * Splits a model's reply. An unknown or missing tag is {@link #HAPPY}: a model that forgets
         * the format still gets a face, and an unknown word is never shown as a mood.
         */
        static Spoken parse(String reply) {
            String text = reply == null ? "" : reply.strip();
            Matcher tag = LEADING_TAG.matcher(text);
            if (!tag.find()) return new Spoken(HAPPY, text);
            String words = text.substring(tag.end()).strip();
            for (Mood mood : values()) {
                if (mood.tag().equalsIgnoreCase(tag.group(1))) return new Spoken(mood, words);
            }
            return new Spoken(HAPPY, words);
        }
    }
}
