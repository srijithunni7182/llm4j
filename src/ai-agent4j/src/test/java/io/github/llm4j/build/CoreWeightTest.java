package io.github.llm4j.build;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;
import java.util.TreeSet;
import org.junit.jupiter.api.Test;

/**
 * The weight rule for the core (principle 8 in CLAUDE.md): every dependency of {@code ai-agent4j}
 * becomes a dependency of every application that uses it. This pins the direct runtime
 * dependencies, so a new one fails the build until it is named here and justified in its pull
 * request. The OpenAPI parser left the core in 6.3.0: it brought about forty jars for one class and
 * now lives in {@code ai-agent4j-tools-openapi}. Maven writes the list before the tests run.
 */
class CoreWeightTest {

    static final Set<String> ALLOWED =
            Set.of(
                    "com.fasterxml.jackson.core:jackson-databind:compile",
                    // YAML prompt files and java.time in stored JSON, at the repository's one
                    // Jackson version
                    "com.fasterxml.jackson.dataformat:jackson-dataformat-yaml:compile",
                    "com.fasterxml.jackson.datatype:jackson-datatype-jsr310:compile",
                    "com.squareup.okhttp3:okhttp-jvm:compile",
                    "org.slf4j:slf4j-api:compile",
                    "org.apache.commons:commons-math3:compile",
                    "org.jsoup:jsoup:compile");

    @Test
    void theCoreDependsOnJacksonOkHttpSlf4jCommonsMathAndJsoupOnly() throws Exception {
        assertThat(shipped()).containsExactlyInAnyOrderElementsOf(ALLOWED);
    }

    @Test
    void theOpenApiParserIsNotADependencyOfTheCore() throws Exception {
        assertThat(shipped()).noneMatch(d -> d.startsWith("io.swagger"));
    }

    private static Set<String> shipped() throws Exception {
        Path list = Path.of("target", "weight", "dependencies.txt");
        assertThat(list).isRegularFile();
        Set<String> shipped = new TreeSet<>();
        for (String raw : Files.readAllLines(list)) {
            String line = raw.replaceAll("\u001B\\[[0-9;]*m", "").strip();
            int note = line.indexOf(" -- ");
            if (note >= 0) line = line.substring(0, note).strip();
            String[] parts = line.split(":");
            if (parts.length < 5 || parts[parts.length - 1].startsWith("test")) continue;
            shipped.add(parts[0] + ":" + parts[1] + ":" + parts[parts.length - 1]);
        }
        return shipped;
    }
}
