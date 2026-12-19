package io.github.llm4j.loom.cli;

import io.github.llm4j.LLMClient;
import io.github.llm4j.batch.BatchCheckpoint;
import io.github.llm4j.batch.BatchHandle;
import io.github.llm4j.batch.BatchItem;
import io.github.llm4j.batch.BatchResult;
import io.github.llm4j.batch.Batches;
import io.github.llm4j.batch.ChatItem;
import io.github.llm4j.loom.execution.LLMClientFactory;
import io.github.llm4j.loom.execution.ProviderSpec;
import io.github.llm4j.model.LLMRequest;
import io.github.llm4j.model.LLMResponse;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;
import java.util.stream.Stream;

/**
 * Runs work that makes model calls with those calls sent as one batch per model (R11, {@code weave
 * eval --batch}). Three passes: the work runs once against clients that only record the requests
 * they are asked, the recorded requests are sent per model through {@link Batches} (the provider's
 * batch API, else ordinary calls through the fallback), and the work runs again against clients
 * that answer from the batch. A request the batch did not answer, or that the first pass never
 * reached (a retry after a bad answer), is sent as an ordinary call.
 *
 * <p>Each model's batch is journaled in {@code checkpoints} (R13), keyed by a hash of its
 * requests: a crashed run resumes its batches, a run whose dataset or script changed is refused
 * until {@code restart} discards the record, and a record is deleted once its answers are read.
 */
final class BatchedModels {

    /** Thrown by a recording client: the first pass only collects requests. */
    static final class Deferred extends RuntimeException {
        Deferred() {
            super("recorded for the batch; answered in the second pass", null, false, false);
        }
    }

    private record Target(ProviderSpec provider, String model) {
        String label() {
            return provider == null ? model : provider.name() + "/" + model;
        }
    }

    private final LLMClientFactory real;
    private final Path checkpoints;
    private final boolean restart;
    private final PrintStream out;
    private final Function<LLMClient, Batches> batchesFor;

    BatchedModels(
            LLMClientFactory real,
            Path checkpoints,
            boolean restart,
            PrintStream out,
            Function<LLMClient, Batches> batchesFor) {
        this.real = Objects.requireNonNull(real, "real");
        this.checkpoints = Objects.requireNonNull(checkpoints, "checkpoints");
        this.restart = restart;
        this.out = Objects.requireNonNull(out, "out");
        this.batchesFor = Objects.requireNonNull(batchesFor, "batchesFor");
    }

    /** The default batches: the fallback allowed, so a model with no batch API still runs. */
    static Batches defaultBatches(LLMClient client) {
        return Batches.builder(client).fallback(Batches.Fallback.CONCURRENT).build();
    }

    /** Runs {@code work} with its model calls batched, and returns what its second pass returned. */
    <T> T run(Function<LLMClientFactory, T> work) {
        Map<Target, List<LLMRequest>> asked = new LinkedHashMap<>();
        work.apply(recording(asked));
        Map<Target, Map<LLMRequest, LLMResponse>> answers = new HashMap<>();
        for (Map.Entry<Target, List<LLMRequest>> e : asked.entrySet()) {
            answers.put(e.getKey(), batch(e.getKey(), e.getValue()));
        }
        return work.apply(replaying(answers));
    }

    private Map<LLMRequest, LLMResponse> batch(Target target, List<LLMRequest> requests) {
        List<LLMRequest> distinct = requests.stream().distinct().toList();
        List<BatchItem> items = new ArrayList<>();
        for (int i = 0; i < distinct.size(); i++) items.add(new ChatItem("n" + i, distinct.get(i)));
        LLMClient client = clientFor(real, target);
        Batches batches = batchesFor.apply(client);
        BatchCheckpoint checkpoint =
                BatchCheckpoint.file(checkpoints.resolve(safe(target.label()) + ".json"));
        if (restart) batches.restart(checkpoint);
        BatchHandle handle = batches.submitOnce(items, checkpoint, key(distinct));
        out.println(
                "batch: "
                        + target.label()
                        + ": "
                        + items.size()
                        + " calls, "
                        + (handle.mode() == io.github.llm4j.batch.BatchMode.NATIVE
                                ? "on " + handle.provider() + "'s batch API; this may take hours"
                                : "as ordinary calls (no batch API for this model)"));
        List<BatchResult> results = batches.await(handle);
        checkpoint.clear();
        Map<LLMRequest, LLMResponse> byRequest = new HashMap<>();
        int answered = 0;
        for (int i = 0; i < results.size(); i++) {
            if (results.get(i) instanceof BatchResult.Succeeded ok) {
                byRequest.put(distinct.get(i), ok.response());
                answered++;
            }
        }
        out.println("batch: " + target.label() + ": " + answered + " of " + items.size() + " answered");
        return byRequest;
    }

    /** A key for the work: the same requests in the same order give the same key. */
    static String key(List<LLMRequest> requests) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            for (LLMRequest r : requests) {
                digest.update(r.toString().getBytes(StandardCharsets.UTF_8));
                digest.update((byte) 0);
            }
            return HexFormat.of().formatHex(digest.digest()).substring(0, 32);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is not available", e);
        }
    }

    private static String safe(String label) {
        return label.replaceAll("[^A-Za-z0-9._-]", "_");
    }

    private static LLMClient clientFor(LLMClientFactory factory, Target target) {
        return target.provider() == null
                ? factory.createClient(target.model())
                : factory.createClient(target.provider(), target.model());
    }

    private static LLMClientFactory recording(Map<Target, List<LLMRequest>> asked) {
        return new LLMClientFactory() {
            @Override
            public LLMClient createClient(String model) {
                return recorder(new Target(null, model), asked);
            }

            @Override
            public LLMClient createClient(ProviderSpec provider, String model) {
                return recorder(new Target(provider, model), asked);
            }
        };
    }

    private static LLMClient recorder(Target target, Map<Target, List<LLMRequest>> asked) {
        return new LLMClient() {
            @Override
            public LLMResponse chat(LLMRequest request) {
                synchronized (asked) {
                    asked.computeIfAbsent(target, t -> new ArrayList<>()).add(request);
                }
                throw new Deferred();
            }

            @Override
            public Stream<LLMResponse> chatStream(LLMRequest request) {
                throw new Deferred();
            }
        };
    }

    private LLMClientFactory replaying(Map<Target, Map<LLMRequest, LLMResponse>> answers) {
        return new LLMClientFactory() {
            @Override
            public LLMClient createClient(String model) {
                Target target = new Target(null, model);
                return replayer(target, answers.getOrDefault(target, Map.of()));
            }

            @Override
            public LLMClient createClient(ProviderSpec provider, String model) {
                Target target = new Target(provider, model);
                return replayer(target, answers.getOrDefault(target, Map.of()));
            }

            @Override
            public String problem(String modelName) {
                return real.problem(modelName);
            }
        };
    }

    private LLMClient replayer(Target target, Map<LLMRequest, LLMResponse> answered) {
        return new LLMClient() {
            private LLMClient live;

            @Override
            public LLMResponse chat(LLMRequest request) {
                LLMResponse response = answered.get(request);
                return response != null ? response : live().chat(request);
            }

            @Override
            public Stream<LLMResponse> chatStream(LLMRequest request) {
                return live().chatStream(request);
            }

            private synchronized LLMClient live() {
                if (live == null) live = clientFor(real, target);
                return live;
            }
        };
    }
}
