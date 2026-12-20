package io.github.llm4j.loom.execution;

import io.github.llm4j.telemetry.ModelCallEvent;
import io.github.llm4j.LLMClient;
import io.github.llm4j.batch.BatchCheckpoint;
import io.github.llm4j.batch.BatchHandle;
import io.github.llm4j.batch.BatchItem;
import io.github.llm4j.batch.BatchListener;
import io.github.llm4j.batch.BatchMode;
import io.github.llm4j.batch.BatchNotSupportedException;
import io.github.llm4j.batch.BatchProgress;
import io.github.llm4j.batch.BatchResult;
import io.github.llm4j.batch.BatchStateUnknownException;
import io.github.llm4j.batch.Batches;
import io.github.llm4j.batch.ChatItem;
import io.github.llm4j.loom.ast.ExtractStmt;
import io.github.llm4j.loom.ast.ForEachStmt;
import io.github.llm4j.loom.ast.IntentClassifyStmt;
import io.github.llm4j.loom.ast.Statement;
import io.github.llm4j.model.LLMRequest;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.logging.Logger;

/**
 * Runs the batch of a {@code batch for each} (docs/specs/38-batch-requests, R22): the request its
 * one step makes for each item is learned without calling a model, the requests are sent as one
 * batch through the step's own metered client (so budgets and masking apply, R8, R9), and the
 * answers are kept for the items to read as they run in turn. The batch is journaled under the
 * step's id (R13): a crashed run resumes it, a run that cannot tell whether it was sent refuses to
 * send it again until the host calls {@code journal.restartBatch(stepId)}.
 *
 * <p>Where the step's model has no batch API the loop is refused, unless it says {@code fallback
 * concurrent}; models that stand in for real ones (scripted under {@code weave test}, mock values)
 * run the items as ordinary calls, as the unbatched loop would, since nothing is paid.
 */
final class BatchLoop {

    private static final Logger log = Logger.getLogger(BatchLoop.class.getName());

    /** The journal category of a step that cannot tell whether its batch was sent. */
    static final String STATE_UNKNOWN = "batch_state_unknown";

    /** What {@link #prefetch} fetched: the requests answered, and where the batch is journaled. */
    record Prefetched(List<LLMRequest> requests, BatchCheckpoint checkpoint) {
        static final Prefetched NONE = new Prefetched(List.of(), null);

        /** Forgets the journaled batch, once every item has read its answer. */
        void done() {
            if (checkpoint != null) checkpoint.clear();
        }
    }

    private final HarnessExecutor executor;

    BatchLoop(HarnessExecutor executor) {
        this.executor = executor;
    }

    /**
     * Sends the step's requests for every item not yet journaled as one batch, waits for it, and
     * keeps the answers in the executor's {@link BatchAnswers}.
     */
    Prefetched prefetch(
            ForEachStmt each, List<?> items, String parent, Map<String, Object> outer) {
        Statement step = each.getBody().get(0); // weave check: exactly one
        JournalCheckpoint checkpoint = new JournalCheckpoint(executor.journal(), parent);
        LLMClient client = clientOf(step);
        if (client == null) return Prefetched.NONE;
        Batches batches = batches(each, client, parent);
        if (checkpoint.restartAsked()) {
            batches.restart(checkpoint);
            checkpoint.restartDone();
        }
        List<Integer> indices =
                checkpoint.load()
                        .map(e -> indices(e.itemIds()))
                        .orElseGet(() -> unanswered(items.size(), parent));
        Map<String, LLMRequest> byId = new LinkedHashMap<>();
        for (int i : indices) {
            if (i >= items.size()) continue; // a record for another list: refused below
            List<LLMRequest> asked =
                    executor.atFirstStepOf(each, items, i, parent, outer, () -> requestsOf(step));
            if (!asked.isEmpty()) byId.put("e" + i, asked.get(0));
        }
        if (byId.isEmpty()) return Prefetched.NONE;
        List<LLMRequest> distinct = byId.values().stream().distinct().toList();
        List<BatchItem> batchItems = new ArrayList<>();
        for (Map.Entry<String, LLMRequest> e : byId.entrySet()) {
            batchItems.add(new ChatItem(e.getKey(), e.getValue()));
        }
        BatchHandle handle;
        try {
            handle = batches.submitOnce(batchItems, checkpoint, key(each, distinct));
        } catch (BatchNotSupportedException notNative) {
            if (executor.modelsOffline()) {
                log.info(
                        "batch for each "
                                + each.getItemName()
                                + ": the models are stand-ins, so the items run as ordinary calls");
                return Prefetched.NONE;
            }
            throw new IllegalStateException(
                    "batch for each "
                            + each.getItemName()
                            + " cannot go on the provider's batch API: "
                            + notNative.getMessage()
                            + ". Add 'fallback concurrent' to run it as ordinary calls at the standard"
                            + " price",
                    notNative);
        } catch (BatchStateUnknownException unknown) {
            throw new IllegalStateException(
                    "batch for each "
                            + each.getItemName()
                            + " at step "
                            + parent
                            + " ("
                            + STATE_UNKNOWN
                            + "): "
                            + unknown.getMessage()
                            + ". The host settles it with journal.restartBatch(\""
                            + parent
                            + "\")",
                    unknown);
        }
        submitted(each, parent, handle);
        List<BatchResult> results = batches.await(handle);
        BatchAnswers answers = executor.batchAnswers();
        ModelCallEvent.Batched batch =
                new ModelCallEvent.Batched(
                        handle.mode(), handle.provider(), String.join(",", handle.providerIds()));
        for (int k = 0; k < batchItems.size(); k++) {
            LLMRequest request = byId.get(batchItems.get(k).id());
            BatchResult result = results.get(k);
            if (result instanceof BatchResult.Succeeded ok) answers.answered(request, ok.response(), batch);
            else if (result instanceof BatchResult.Failed failed)
                answers.refused(request, "the batch item failed: " + failed.error().message());
            else if (result instanceof BatchResult.Expired) answers.refused(request, "expired");
            else answers.refused(request, "cancelled");
        }
        return new Prefetched(List.copyOf(byId.values()), checkpoint);
    }

    private LLMClient clientOf(Statement step) {
        if (step instanceof ExtractStmt x) {
            var def = executor.script().findExtractor(x.getExtractor());
            return def == null ? null : executor.batchClientFor(def);
        }
        if (step instanceof IntentClassifyStmt c) {
            var def = executor.script().findIntentClassifier(c.getClassifier());
            return def == null || !executor.chatClassifier(def)
                    ? null
                    : executor.batchClientFor(def);
        }
        return null;
    }

    private List<LLMRequest> requestsOf(Statement step) {
        if (step instanceof ExtractStmt x)
            return executor.extractRunner().firstRequest(x).map(List::of).orElse(List.of());
        if (step instanceof IntentClassifyStmt c)
            return executor.classifyRunner().firstRequests(c);
        return List.of();
    }

    private Batches batches(ForEachStmt each, LLMClient client, String parent) {
        Batches.Builder b =
                Batches.builder(client)
                        .fallback(
                                each.isFallbackConcurrent()
                                        ? Batches.Fallback.CONCURRENT
                                        : Batches.Fallback.REFUSE)
                        .clock(executor.clock())
                        .sleeper(executor.sleeper())
                        .listener(listener(each, parent));
        if (each.getTimeoutMillis() > 0) b.deadline(Duration.ofMillis(each.getTimeoutMillis()));
        return b.build();
    }

    private BatchListener listener(ForEachStmt each, String parent) {
        return new BatchListener() {
            @Override
            public void progress(BatchHandle handle, BatchProgress progress) {
                Map<String, Object> data = counts(each, parent, handle, progress);
                executor.trace(
                        TraceEvent.BATCH_PROGRESS,
                        null,
                        "batch for each "
                                + each.getItemName()
                                + ": "
                                + done(progress)
                                + " of "
                                + progress.total()
                                + " done",
                        data);
            }

            @Override
            public void ended(BatchHandle handle, BatchProgress progress) {
                executor.trace(
                        TraceEvent.BATCH_ENDED,
                        null,
                        "batch for each "
                                + each.getItemName()
                                + " ended: "
                                + progress.succeeded()
                                + " of "
                                + progress.total()
                                + " answered",
                        counts(each, parent, handle, progress));
            }
        };
    }

    private void submitted(ForEachStmt each, String parent, BatchHandle handle) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("step", parent);
        data.put("list", each.getCollectionPath());
        data.put("items", handle.itemCount());
        data.put("mode", handle.mode().name().toLowerCase(java.util.Locale.ROOT));
        data.put("provider", handle.provider());
        executor.trace(
                TraceEvent.BATCH_SUBMITTED,
                null,
                "batch for each "
                        + each.getItemName()
                        + ": "
                        + handle.itemCount()
                        + " item(s) "
                        + (handle.mode() == BatchMode.NATIVE
                                ? "on " + handle.provider() + "'s batch API"
                                : "as ordinary calls (fallback concurrent)"),
                data);
    }

    private static Map<String, Object> counts(
            ForEachStmt each, String parent, BatchHandle handle, BatchProgress progress) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("step", parent);
        data.put("list", each.getCollectionPath());
        data.put("mode", handle.mode().name().toLowerCase(java.util.Locale.ROOT));
        data.put("items", progress.total());
        data.put("succeeded", progress.succeeded());
        data.put("failed", progress.failed());
        data.put("expired", progress.expired());
        data.put("cancelled", progress.cancelled());
        return data;
    }

    private static int done(BatchProgress p) {
        return p.succeeded() + p.failed() + p.expired() + p.cancelled();
    }

    /** The items whose step the journal does not hold yet. */
    private List<Integer> unanswered(int count, String parent) {
        List<Integer> indices = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            if (!ExtractRunner.answered(executor.journal(), parent + "/e" + i + "/b0"))
                indices.add(i);
        }
        return indices;
    }

    private static List<Integer> indices(List<String> itemIds) {
        List<Integer> indices = new ArrayList<>();
        for (String id : itemIds) {
            if (id.matches("e\\d{1,9}")) indices.add(Integer.parseInt(id.substring(1)));
        }
        return indices;
    }

    /** What the batch is for: the loop, and its requests in order. */
    private static String key(ForEachStmt each, List<LLMRequest> requests) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            digest.update(each.getCollectionPath().getBytes(StandardCharsets.UTF_8));
            for (LLMRequest r : requests) {
                digest.update((byte) 0);
                digest.update(fingerprint(r).getBytes(StandardCharsets.UTF_8));
            }
            return HexFormat.of().formatHex(digest.digest()).substring(0, 32);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is not available", e);
        }
    }

    /**
     * Every field of the request that {@code equals} compares, so a changed schema, tool list or
     * setting between a crash and the redeploy is another batch, never the old one's answers.
     * ({@code LLMRequest.toString} leaves several of them out.)
     */
    static String fingerprint(LLMRequest r) {
        return r
                + "|tools="
                + r.getTools()
                + "|toolChoice="
                + r.getToolChoice()
                + "|reasoning="
                + r.isReasoning()
                + "|grounding="
                + r.getGrounding()
                + "|format="
                + r.getResponseFormat()
                + "|cache="
                + r.getPromptCache()
                + "|media="
                + r.getMediaPolicy();
    }

    /** Whether a failure message is a batch whose state is unknown. */
    static Optional<String> category(String message) {
        return message != null && message.contains(STATE_UNKNOWN)
                ? Optional.of(STATE_UNKNOWN)
                : Optional.empty();
    }
}
