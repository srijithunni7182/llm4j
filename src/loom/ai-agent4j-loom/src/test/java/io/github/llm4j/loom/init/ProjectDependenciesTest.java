package io.github.llm4j.loom.init;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Instant;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * weave sees a project's dependencies through target/classpath.txt, and says when the pom names
 * some it cannot see, so a task that needs one does not fail only when it runs (FRAMEWORK_GAPS G19).
 */
class ProjectDependenciesTest {

    @TempDir Path dir;

    private Path project(String dependency) throws Exception {
        Files.writeString(dir.resolve("pom.xml"), "<project><dependencies>\n" + dependency
                + "<dependency><groupId>io.github.srijithunni7182</groupId><artifactId>ai-agent4j-loom</artifactId></dependency>\n"
                + "<dependency><groupId>org.junit.jupiter</groupId><artifactId>junit-jupiter</artifactId><scope>test</scope></dependency>\n"
                + "</dependencies></project>");
        Files.createDirectories(dir.resolve("target/classes"));
        return Files.writeString(dir.resolve("flow.loom"), "workflow Main() { note \"x\" }\n");
    }

    private static final String PDFBOX = "<dependency><groupId>org.apache.pdfbox</groupId><artifactId>pdfbox</artifactId></dependency>\n";

    @Test
    void aDependencyBeyondLlm4jWithNoListIsSaid() throws Exception {
        assertThat(ProjectClasses.dependenciesUnseen(project(PDFBOX))).isTrue();
    }

    @Test
    void onlyLlm4jAndTestDependenciesNeedNoList() throws Exception {
        assertThat(ProjectClasses.dependenciesUnseen(project(""))).isFalse();
    }

    @Test
    void aListNewerThanThePomIsUsedAndOnlyItsEntriesThatExist() throws Exception {
        Path script = project(PDFBOX);
        Path jar = Files.writeString(dir.resolve("pdfbox.jar"), "x");
        Path list = dir.resolve(ProjectClasses.CLASSPATH_FILE);
        Files.writeString(list, jar + File.pathSeparator + dir.resolve("gone.jar"));
        Files.setLastModifiedTime(dir.resolve("pom.xml"), FileTime.from(Instant.parse("2026-01-01T00:00:00Z")));

        assertThat(ProjectClasses.dependenciesUnseen(script)).isFalse();
        assertThat(ProjectClasses.dependencies(dir)).containsExactly(jar.toAbsolutePath().normalize());
        ClassLoader before = Thread.currentThread().getContextClassLoader();
        try {
            assertThat(ProjectClasses.use(script, null, true)).contains(dir.resolve("target/classes"), jar.toAbsolutePath().normalize());
        } finally {
            Thread.currentThread().setContextClassLoader(before);
        }
    }

    @Test
    void aListOlderThanThePomIsStale() throws Exception {
        Path script = project(PDFBOX);
        Path list = dir.resolve(ProjectClasses.CLASSPATH_FILE);
        Files.writeString(list, "");
        Files.setLastModifiedTime(list, FileTime.from(Instant.parse("2026-01-01T00:00:00Z")));

        assertThat(ProjectClasses.dependenciesUnseen(script)).isTrue();
    }

    @Test
    void aScriptOutsideAMavenProjectHasNothingToSay() throws Exception {
        assertThat(ProjectClasses.dependenciesUnseen(Files.writeString(dir.resolve("loose.loom"), "workflow Main() { note \"x\" }"))).isFalse();
    }
}
