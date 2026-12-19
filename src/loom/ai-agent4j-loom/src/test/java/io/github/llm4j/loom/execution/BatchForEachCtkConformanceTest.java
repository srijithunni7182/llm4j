package io.github.llm4j.loom.execution;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.llm4j.LLMClient;
import io.github.llm4j.batch.BatchCapability;
import io.github.llm4j.batch.BatchItem;
import io.github.llm4j.batch.BatchKind;
import io.github.llm4j.batch.BatchProgress;
import io.github.llm4j.batch.BatchProvider;
import io.github.llm4j.batch.BatchResult;
import io.github.llm4j.batch.ChatItem;
import io.github.llm4j.loom.ast.LoomScript;
import io.github.llm4j.loom.lexer.Lexer;
import io.github.llm4j.loom.parser.LoomParser;
import io.github.llm4j.model.LLMRequest;
import io.github.llm4j.model.LLMResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeSet;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/**
 * Runs the canonical {@code batch for each} scenario of the Loom Conformance Test Kit ({@code
 * loom/ctk}) through this runtime, against a provider whose batch API answers from the mock.
 */
class BatchForEachCtkConformanceTest {

    private static final Path CTK = Path.of("..", "ctk").toAbsolutePath().normalize();
    private static final ObjectMapper JSON = new ObjectMapper();

    private static final class Outcome {
        boolean failed;
        final List<List<BatchItem>> batches = new ArrayList<>();
        final AtomicInteger ordinary = new AtomicInteger();
        final List<String> notes = new ArrayList<>();
        final List<String> events = new ArrayList<>();
        Object stored;
    }

    private static Outcome run(JsonNode mock) throws Exception {
        LoomScript script =
                new LoomParser(new Lexer(Files.readString(CTK.resolve("scripts/batch_for_each.loom"))).tokenize())
                        .parseScript();
        Outcome out = new Outcome();
        JsonNode answers = mock.get("answers");
        BatchProvider provider =
                new BatchProvider() {
                    @Override
                    public String providerName() {
                        return "ctk";
                    }

                    @Override
                    public BatchCapability capability(BatchKind kind, String model) {
                        return BatchCapability.of(100, 1_000_000, Duration.ofHours(24), LocalDate.of(2026, 12, 19));
                    }

                    @Override
                    public String submit(BatchKind kind, String model, List<BatchItem> part, String tag) {
                        out.batches.add(List.copyOf(part));
                        return "ctk-" + out.batches.size();
                    }

                    @Override
                    public BatchProgress progress(String id) {
                        return new BatchProgress(true, 0, 0, part(id).size(), 0, 0, 0);
                    }

                    @Override
                    public Stream<BatchResult> results(String id) {
                        return part(id).stream().map(item -> answer(item, answers));
                    }

                    private List<BatchItem> part(String id) {
                        return out.batches.get(Integer.parseInt(id.substring(4)) - 1);
                    }

                    @Override
                    public void cancel(String id) {}
                };
        LLMClient model =
                new LLMClient() {
                    @Override
                    public LLMResponse chat(LLMRequest request) {
                        if (request.getMessages().toString().contains("You plan."))
                            return LLMResponse.builder().content(mock.get("plan").toString()).model("m").build();
                        out.ordinary.incrementAndGet();
                        return LLMResponse.builder().content("{\"vendor\": \"ordinary\"}").model("m").build();
                    }

                    @Override
                    public Stream<LLMResponse> chatStream(LLMRequest request) {
                        return Stream.empty();
                    }

                    @Override
                    public Optional<BatchProvider> batchProvider() {
                        return Optional.of(provider);
                    }
                };
        HarnessExecutor executor = new HarnessExecutor(script, new ToolRegistry(), name -> model);
        executor.setSleeper(d -> {});
        executor.addTraceListener(
                e -> {
                    if (e.type().equals(TraceEvent.NOTE)) out.notes.add(e.text());
                    if (e.type().startsWith("batch_") || e.type().equals(TraceEvent.FANOUT_EXCEEDED))
                        out.events.add(e.type());
                });
        executor.initialize();
        try {
            executor.executeWorkflow("main", new HashMap<>(Map.of("goal", mock.get("goal").asText())));
        } catch (RuntimeException e) {
            out.failed = true;
        }
        out.stored = executor.getContext().getVariable("invoices");
        return out;
    }

    private static BatchResult answer(BatchItem item, JsonNode answers) {
        String text = ((ChatItem) item).request().getMessages().toString();
        var fields = answers.fields();
        while (fields.hasNext()) {
            var e = fields.next();
            if (!text.contains(e.getKey())) continue;
            if (e.getValue().isTextual() && e.getValue().asText().equals("expired"))
                return new BatchResult.Expired(item.id());
            return new BatchResult.Succeeded(
                    item.id(), LLMResponse.builder().content(e.getValue().toString()).model("m").build());
        }
        return new BatchResult.Expired(item.id());
    }

    @Test
    void theOutcomeMatchesTheCanonicalOne() throws Exception {
        JsonNode mock = JSON.readTree(Files.readString(CTK.resolve("mocks/batch_for_each.json")));
        JsonNode expected = JSON.readTree(Files.readString(CTK.resolve("traces/batch_for_each.json"))).get("cases");

        for (String name : List.of("within", "over")) {
            Outcome o = run(mock.get(name));
            JsonNode want = expected.get(name);
            assertThat(o.failed).as(name).isEqualTo("failed".equals(want.get("outcome").asText()));
            assertThat(o.batches).as(name).hasSize(want.get("batches").asInt());
            assertThat(o.batches.stream().mapToInt(List::size).sum()).as(name).isEqualTo(want.get("batchItems").asInt());
            assertThat(o.ordinary).as(name).hasValue(want.get("ordinaryCalls").asInt());
            List<String> stored = new ArrayList<>();
            want.get("stored").forEach(n -> stored.add(n.asText()));
            assertThat(o.stored instanceof Map<?, ?> m ? new TreeSet<>(m.keySet().stream().map(String::valueOf).toList()) : new TreeSet<String>())
                    .as(name)
                    .containsExactlyElementsOf(new TreeSet<>(stored));
            List<String> notes = new ArrayList<>();
            want.get("notes").forEach(n -> notes.add(n.asText()));
            assertThat(o.notes).as(name).containsExactlyElementsOf(notes);
            List<String> events = new ArrayList<>();
            want.get("events").forEach(n -> events.add(n.asText()));
            assertThat(o.events).as(name).containsAll(events);
        }
    }
}
