package io.github.llm4j.loom.cli;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.llm4j.LLMClient;
import io.github.llm4j.batch.BatchCapability;
import io.github.llm4j.batch.BatchItem;
import io.github.llm4j.batch.BatchKind;
import io.github.llm4j.batch.BatchProgress;
import io.github.llm4j.batch.BatchProvider;
import io.github.llm4j.batch.BatchResult;
import io.github.llm4j.batch.BatchStateUnknownException;
import io.github.llm4j.batch.Batches;
import io.github.llm4j.batch.ChatItem;
import io.github.llm4j.loom.execution.LLMClientFactory;
import io.github.llm4j.model.LLMRequest;
import io.github.llm4j.model.LLMResponse;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** R11 and R13: {@code weave eval --batch} sends a run's calls as one batch per model. */
class BatchedModelsTest {

    @TempDir Path dir;
    private final ByteArrayOutputStream printed = new ByteArrayOutputStream();
    private final PrintStream out = new PrintStream(printed, true, StandardCharsets.UTF_8);

    /** A model whose batch API echoes each request's text; ordinary calls are counted. */
    private static final class Model implements BatchProvider {
        final List<List<String>> parts = new ArrayList<>();
        final Map<String, List<BatchItem>> items = new HashMap<>();
        final List<String> ordinaryCalls = new ArrayList<>();
        boolean batchApi = true;

        LLMClient client() {
            return new LLMClient() {
                @Override
                public LLMResponse chat(LLMRequest request) {
                    ordinaryCalls.add(text(request));
                    return LLMResponse.builder().content("live " + text(request)).build();
                }

                @Override
                public Stream<LLMResponse> chatStream(LLMRequest request) {
                    return Stream.of(chat(request));
                }

                @Override
                public Optional<BatchProvider> batchProvider() {
                    return batchApi ? Optional.of(Model.this) : Optional.empty();
                }
            };
        }

        @Override
        public String providerName() {
            return "fake";
        }

        @Override
        public BatchCapability capability(BatchKind kind, String model) {
            return BatchCapability.of(
                    100, 10_000_000, Duration.ofHours(24), LocalDate.of(2026, 12, 19));
        }

        @Override
        public String submit(BatchKind kind, String model, List<BatchItem> part, String tag) {
            String id = "part-" + (parts.size() + 1);
            parts.add(part.stream().map(i -> text(((ChatItem) i).request())).toList());
            items.put(id, List.copyOf(part));
            return id;
        }

        @Override
        public BatchProgress progress(String id) {
            return new BatchProgress(true, 0, 0, 0, 0, 0, 0);
        }

        @Override
        public Stream<BatchResult> results(String id) {
            return items.get(id).stream()
                    .map(
                            i ->
                                    new BatchResult.Succeeded(
                                            i.id(),
                                            LLMResponse.builder()
                                                    .content(
                                                            "batched "
                                                                    + text(((ChatItem) i).request()))
                                                    .build()));
        }

        @Override
        public void cancel(String id) {}
    }

    private static String text(LLMRequest r) {
        return r.getMessages().get(r.getMessages().size() - 1).getContent();
    }

    private static LLMRequest ask(String text) {
        return LLMRequest.builder().model("m").addUserMessage(text).build();
    }

    private static LLMClientFactory factory(Model model) {
        return name -> model.client();
    }

    /** Work like the node cases: each case asks once and keeps the answer, or the error. */
    private static Function<LLMClientFactory, List<String>> cases(String... texts) {
        return models -> {
            List<String> answers = new ArrayList<>();
            for (String t : texts) {
                try {
                    answers.add(models.createClient("m").chat(ask(t)).getContent());
                } catch (RuntimeException e) {
                    answers.add("error");
                }
            }
            return answers;
        };
    }

    private BatchedModels batched(Model model, boolean restart) {
        return new BatchedModels(
                factory(model),
                dir.resolve("batches"),
                restart,
                out,
                c -> Batches.builder(c).fallback(Batches.Fallback.CONCURRENT).sleeper(d -> {}).build());
    }

    @Test
    void everyCallIsOneItemOfOneBatchAndTheCasesReadTheBatchedAnswers() {
        Model model = new Model();

        List<String> answers = batched(model, false).run(cases("one", "two", "one"));

        assertThat(model.parts).containsExactly(List.of("one", "two")); // asked twice, sent once
        assertThat(answers).containsExactly("batched one", "batched two", "batched one");
        assertThat(model.ordinaryCalls).isEmpty();
        assertThat(printed.toString(StandardCharsets.UTF_8))
                .contains("batch: m: 2 calls, on fake's batch API")
                .contains("batch: m: 2 of 2 answered");
    }

    @Test
    void aCallTheFirstPassNeverMadeIsAnOrdinaryCall() {
        Model model = new Model();
        Function<LLMClientFactory, List<String>> retrying =
                models -> {
                    try {
                        String first = models.createClient("m").chat(ask("one")).getContent();
                        String second = models.createClient("m").chat(ask("again")).getContent();
                        return List.of(first, second);
                    } catch (RuntimeException e) {
                        return List.of("error");
                    }
                };

        List<String> answers = batched(model, false).run(retrying);

        assertThat(answers).containsExactly("batched one", "live again");
        assertThat(model.ordinaryCalls).containsExactly("again");
    }

    @Test
    void aModelWithNoBatchApiRunsAsOrdinaryCallsAndSaysSo() {
        Model model = new Model();
        model.batchApi = false;

        List<String> answers = batched(model, false).run(cases("one"));

        assertThat(answers).containsExactly("live one");
        assertThat(printed.toString(StandardCharsets.UTF_8)).contains("as ordinary calls");
    }

    @Test
    void theRecordIsDeletedOnceTheAnswersAreRead() throws Exception {
        batched(new Model(), false).run(cases("one"));
        try (Stream<Path> left = Files.list(dir.resolve("batches"))) {
            assertThat(left).isEmpty();
        }
    }

    @Test
    void aRecordForOtherWorkIsRefusedUntilRestarted() {
        Model model = new Model();
        // a run that stopped after its batch was accepted, for a dataset that has since changed
        io.github.llm4j.batch.BatchCheckpoint.file(dir.resolve("batches/m.json"))
                .save(
                        new io.github.llm4j.batch.BatchCheckpoint.Entry(
                                "llm4j-old", "other-work", List.of("n0"), null));

        assertThatThrownBy(() -> batched(model, false).run(cases("one")))
                .isInstanceOf(BatchStateUnknownException.class)
                .hasMessageContaining("other work");
        assertThat(model.parts).isEmpty();

        assertThat(batched(model, true).run(cases("one"))).containsExactly("batched one");
    }

    @Test
    void theKeyChangesWithTheRequests() {
        assertThat(BatchedModels.key(List.of(ask("a"))))
                .isEqualTo(BatchedModels.key(List.of(ask("a"))))
                .isNotEqualTo(BatchedModels.key(List.of(ask("b"))));
    }

    @Test
    void theCheckpointsLiveBesideTheScript() {
        assertThat(EvalCommand.batchCheckpoints(Path.of("/w/flows/triage.loom")))
                .isEqualTo(Path.of("/w/flows/.loom/batches/triage"));
    }

    @Test
    void aMockRunWithBatchSaysThereIsNothingToBatch() throws Exception {
        Files.writeString(dir.resolve("pom.xml"), "<project/>");
        Path script = dir.resolve("src/main/resources/main.loom");
        Files.createDirectories(script.getParent());
        Files.writeString(script, "workflow Main(text) {\n    note \"got {text}\"\n}\n");
        Path golden = dir.resolve("src/test/resources/eval/golden");
        Files.createDirectories(golden);
        Files.writeString(golden.resolve("workflow.yaml"), "- id: w-1\n  input: hello\n");
        ByteArrayOutputStream all = new ByteArrayOutputStream();
        PrintStream oldOut = System.out;
        PrintStream oldErr = System.err;
        System.setOut(new PrintStream(all, true, StandardCharsets.UTF_8));
        System.setErr(new PrintStream(all, true, StandardCharsets.UTF_8));
        int code;
        try {
            picocli.CommandLine cli = WeaveCLI.commandLine();
            cli.setOut(new java.io.PrintWriter(all, true, StandardCharsets.UTF_8));
            code = cli.execute("eval", script.toString(), "--mock", "--batch", "--no-env-file");
        } finally {
            System.setOut(oldOut);
            System.setErr(oldErr);
        }
        assertThat(all.toString(StandardCharsets.UTF_8))
                .contains("batch: a mock run asks no model, so nothing is batched");
        assertThat(code).isZero();
    }
}
