package io.github.llm4j.batch;

import static io.github.llm4j.batch.FakeClient.item;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.llm4j.routing.ProviderTier;
import io.github.llm4j.routing.RoutingLLMClient;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/**
 * R7: every named {@code LLMClient} implementation in the repository's main sources either keeps
 * its guarantee for batches (it declares {@code batchProvider()}, reviewed) or hides them (it keeps
 * the empty default). A new implementation fails this test until it is put on one of the lists.
 */
class BatchWrapperCensusTest {

    /** Wrappers that apply their own guarantee to a batch: reviewed in phase 38b. */
    private static final Set<String> BATCH_AWARE =
            Set.of(
                    "DefaultLLMClient",
                    "MaskingLLMClient",
                    "BudgetedLLMClient",
                    "JudgeMeter",
                    "ServedModelRecorder",
                    "LlmCallCounter");

    /** Clients that hide batches: a router (R17), test doubles and examples. */
    private static final Set<String> HIDING =
            Set.of(
                    "RoutingLLMClient",
                    "Transcript",
                    "FakeJudge",
                    "ScriptedClient",
                    "MeteredLLMClient",
                    "DemoLLMClient");

    private static final Pattern IMPLEMENTS =
            Pattern.compile("implements[^{;]*\\bLLMClient\\b[^{;]*\\{");
    private static final Pattern DECLARES =
            Pattern.compile("Optional<[\\w.]*BatchProvider>\\s+batchProvider\\(\\)\\s*\\{");

    private static Map<String, Boolean> implementations() throws IOException {
        Path repository = Path.of("../..").toAbsolutePath().normalize();
        Map<String, Boolean> found = new TreeMap<>();
        try (Stream<Path> files = Files.walk(repository.resolve("src"))) {
            for (Path file :
                    files.filter(f -> f.toString().endsWith(".java"))
                            .filter(f -> f.toString().contains("/src/main/java/"))
                            .filter(
                                    f ->
                                            !f.toString().contains("/target/")
                                                    && !f.toString().contains("/node_modules/"))
                            .toList()) {
                String source = Files.readString(file);
                if (IMPLEMENTS.matcher(source).find()) {
                    String name = file.getFileName().toString().replace(".java", "");
                    found.put(name, DECLARES.matcher(source).find());
                }
            }
        }
        return found;
    }

    @Test
    void everyClientImplementationIsReviewedForBatches() throws IOException {
        Map<String, Boolean> found = implementations();

        assertThat(found.keySet())
                .as("implementations not yet reviewed for batches (R7)")
                .isSubsetOf(union());
        found.forEach(
                (name, declares) -> {
                    if (BATCH_AWARE.contains(name)) {
                        assertThat(declares)
                                .as(
                                        name
                                                + " is reviewed as batch-aware and declares batchProvider()")
                                .isTrue();
                    } else {
                        assertThat(declares)
                                .as(name + " must hide batches: keep the empty default")
                                .isFalse();
                    }
                });
        assertThat(found.keySet())
                .as("the census finds the wrappers it knows")
                .containsAll(BATCH_AWARE);
    }

    @Test
    void aBatchThroughARouterRunsAsRoutedCallsAndNeverReachesTheBatchApi() {
        FakeBatchProvider provider =
                new FakeBatchProvider("fake")
                        .supporting(
                                BatchCapability.of(
                                        10,
                                        10_000_000,
                                        Duration.ofHours(24),
                                        LocalDate.of(2026, 12, 19)));
        FakeClient client = new FakeClient(provider);
        RoutingLLMClient router =
                RoutingLLMClient.builder().addClient(ProviderTier.BALANCED, client).build();

        assertThatThrownBy(() -> Batches.builder(router).build().submit(List.of(item("a", "m"))))
                .isInstanceOf(BatchNotSupportedException.class);
        List<BatchResult> results =
                Batches.builder(router)
                        .fallback(Batches.Fallback.CONCURRENT)
                        .build()
                        .run(List.of(item("a", "m")));

        assertThat(results).singleElement().isInstanceOf(BatchResult.Succeeded.class);
        assertThat(provider.submitted()).isEmpty();
        assertThat(client.calls).hasSize(1);
    }

    private static Set<String> union() {
        java.util.HashSet<String> all = new java.util.HashSet<>(BATCH_AWARE);
        all.addAll(HIDING);
        return all;
    }
}
