package io.github.llm4j.examples.tinker;

import io.github.llm4j.agent.Tool;
import java.util.Map;
import java.util.Objects;

/**
 * One of Tinker's senses: a {@link Tool} with a name, a description the model reads, a schema for
 * its arguments and a reading that turns the arguments into a short observation.
 */
final class Sense implements Tool {

    /** What a sense does with its arguments. */
    @FunctionalInterface
    interface Reading {
        String read(Arguments args) throws Exception;
    }

    /** The model's arguments, read defensively: they are untrusted text. */
    record Arguments(Map<String, Object> values) {
        static final int MAX_TEXT = 120;

        Arguments {
            values = values == null ? Map.of() : Map.copyOf(values);
        }

        /** A trimmed, bounded string argument, or {@code fallback} when absent or blank. */
        String text(String name, String fallback) {
            Object value = values.get(name);
            String text = value == null ? "" : value.toString().strip();
            if (text.isEmpty()) return fallback;
            return text.length() > MAX_TEXT ? text.substring(0, MAX_TEXT) : text;
        }
    }

    private final String name;
    private final String description;
    private final Map<String, Object> schema;
    private final Reading reading;

    Sense(String name, String description, Map<String, Object> schema, Reading reading) {
        this.name = Objects.requireNonNull(name, "name");
        this.description = Objects.requireNonNull(description, "description");
        this.schema = Map.copyOf(Objects.requireNonNull(schema, "schema"));
        this.reading = Objects.requireNonNull(reading, "reading");
    }

    @Override
    public String getName() {
        return name;
    }

    @Override
    public String getDescription() {
        return description;
    }

    @Override
    public Map<String, Object> getParametersSchema() {
        return schema;
    }

    @Override
    public String execute(Map<String, Object> args) throws Exception {
        return reading.read(new Arguments(args));
    }
}
