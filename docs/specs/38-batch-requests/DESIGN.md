# Phase 38 design: batch requests

Status: **final** (written 2026-12-19, amended the same day after a review against every module of the stack, §6b and §6c; **all sixteen decisions taken by the owner on 2026-12-19**, §7; five of them changed the draft: B5, B10, B11, B12 and B13). Layer: core (`ai-agent4j`: a batch API, the providers, budgets, prices, masking, call telemetry), eval4j and eval4j-report, Loom (`weave eval`, `weave doctor`, the trace), loom-inspect-core, loom-inspect and loom-fabric (cost and latency of batched calls), the Spring Boot starter, the VS Code extension, the CTK, docs. **One addition to the Loom language**: `batch for each` (R22).
Documents: [TEST_STRATEGY.md](TEST_STRATEGY.md), [VERIFICATION.md](VERIFICATION.md). Builds on phase 30 (a capability each provider declares, data recorded from the docs on a date) and phase 31 (cache rates in `PriceTable`).

## 1. Problem

Many calls an llm4j user makes do not need an answer in seconds: running a golden dataset through `weave eval`, an LLM judge over hundreds of cases, `ClassifierComparison` across models, an extractor over a folder of documents at night. Today each of these is a stream of ordinary calls, paid at the full price and bounded by the per-minute rate limits.

Most large providers now sell the same calls **asynchronously, in bulk, at about half the price**: the caller submits many independent requests at once, the provider runs them within a window (usually 24 hours), and the caller fetches the results. Batches also have their own, larger rate limits.

llm4j has no way to use this. A user who wants the discount has to leave the library, write the provider's JSONL by hand, and lose the budgets, PII masking, secret handling and telemetry that the library otherwise gives every call.

Not every provider offers batches, and those that do differ in size limits, windows, discounts and wire formats (§3). The design must give one API everywhere, use the discount where it exists, and **never quietly weaken a guarantee** where it does not.

## 2. Goals and non-goals

Goals:

- One Java API to submit a set of **independent, single-turn** requests and get one result per request back (R1 to R4).
- The provider's native batch API where the provider and the model support it; a declared, bounded fallback of ordinary concurrent calls everywhere else, chosen by the developer (R5).
- Budgets, PII masking, per-host secrets and telemetry apply to a batch exactly as they apply to a call (R7 to R10).
- A batch survives the process that submitted it: it can be resumed from a small handle after a restart (R6).
- `weave eval` and eval4j can use it for judges and stateless node cases (R11).
- Every provider the repository serves is accounted for, with the reason when it is left out (§4).
- Every module of the stack is accounted for: what it must do with a batch, or why it is not affected (§6c).
- A crash never makes a user pay for the same batch twice (R13).
- What a dashboard shows for a batch is true: the batch price, and no latency spikes made of a 24-hour wait (R14, R15).
- Embedding requests can be batched too, with a new OpenAI embedding provider beside Gemini's (R21).
- A workflow can batch one stateless step over a bounded list with `batch for each` (R22).

Non-goals:

- **Agents and whole workflows.** A tool-calling agent's next turn depends on its last one, so its calls cannot be submitted together. Only independent single calls are batched; inside a workflow, only the one stateless step of a `batch for each` (R22).
- Streaming (a batch has no stream).
- Image batches. The same sealed item type can take them later.
- Bringing **all** embedding calls (batched or not) under budgets and PII masking. `EmbeddingProvider` is not an `LLMClient`, so today neither applies to it; batched embeddings are no weaker than unbatched ones, and the gap is a follow-up (O9).
- Several steps per item in `batch for each`, and batch-aware routing (B11, B14).
- OpenAI's discounted background windows on the Responses API (2 h and 8 h, reported at 30% and 40% off) and other "flex" tiers. They are a per-call service tier, not a batch, and belong with a later service-tier setting (O3).
- Reading a provider's documentation at run time. Support is **data** in the repository, recorded from the docs on a date (as phase 30, N9).

## 3. What the providers' documentation says (read 2026-12-19)

Read on the date above, from the vendors' pages and, where marked ▲, from secondary sources or search summaries only. Items marked ? could not be confirmed. As in phase 30, every ▲ and ? must be settled by a recorded fixture before that provider is switched on (B6).

| Provider | Batch API | Discount | Window | Size limits | How requests go in, how results come out |
|---|---|---|---|---|---|
| **OpenAI** | yes | 50% | `24h` only | ? (a queued-token limit per model, separate from per-minute limits) | a JSONL file uploaded to the Files API (`purpose: batch`), then `POST /v1/batches` naming the file and the endpoint; endpoints include `/v1/chat/completions` and `/v1/responses`; results are an output file and an error file, each line keyed by `custom_id` |
| **Anthropic** | yes (Message Batches) | 50% | results when all finish or after 24 h; unfinished requests expire | 100,000 requests or 256 MB per batch; a queue cap per tier ▲ | the requests inline in one JSON body (`custom_id` plus Messages `params`); results as JSONL from a results URL, kept 29 days; expired requests are not billed ▲ |
| **Google Gemini** | yes (batch mode) | 50% | target 24 h; jobs pending over 48 h expire ▲ | inline about 20 MB; a JSONL file through the File API up to 2 GB | `batchGenerateContent` with inline `GenerateContentRequest`s or a file; results inline or as a file; whether cached tokens stack with the batch rate ▲ |
| **xAI** | yes | "reduced pricing" ? (rate not confirmed) | ? | ? | create a batch, then `POST /v1/batches/{id}/requests` to add requests, then poll and list results ▲; not every model accepts batch requests |
| **Groq** (generic kind) | yes ▲ | 50% ▲; does not stack with caching ▲ | 24 h to 7 days, chosen ▲ | 50,000 lines, 200 MB ▲ | OpenAI-style JSONL file ▲ |
| **Together** (generic kind) | yes ▲ | 50% on selected models ▲ | best effort 24 h ▲ | ? | OpenAI-style JSONL file ▲; billed only for successful completions ▲ |
| **Kimi** (Moonshot) | yes ▲ | 40% ▲, on some models only ▲ | 12 h to 7 days ▲ | ? | ? |
| **DeepSeek** (generic kind) | no batch API found | | | | |
| **Perplexity**, **Qwen**, **Sarvam** | not found ? | | | | |
| **Ollama** | no: it runs locally or on Ollama Cloud, and there is no discount to get | | | | |

Embeddings: OpenAI's batch endpoint list includes `/v1/embeddings` (from its API reference). Whether Gemini's batch mode takes embedding requests, and in what shape, was **not** confirmed ? (O8).

What all the native APIs share, and what the design relies on:

- each request carries a **caller-chosen id** that comes back with its result; results may arrive in **any order**;
- each request can **fail on its own** (an error per item) while the batch succeeds;
- requests not run within the window **expire**; a batch can be **cancelled**, and already finished items keep their results;
- results are fetched **after** the batch ends, from a place that is kept for a limited time.

## 4. Every provider the repository serves

| Provider kind in the repo | Decision |
|---|---|
| `openai` (chat), `openai` with `api: responses` | native batch, through a JSONL file; built first, because the generic kind and probably xAI and Kimi reuse its format (B5) |
| `google` | native batch, inline up to the documented size, then a file |
| `anthropic` | native batch, inline JSON |
| `xai` | native batch once its fixture settles the shape and the models (B6) |
| `kimi` (preview vendor) | off until a fixture exists, as for every preview vendor |
| `openai_compatible` (generic: Groq, Together, Mistral, DeepSeek, vLLM, …) | **fallback by default.** A user who knows their server takes OpenAI-style batch files can say so in the dialect builder (B7), as phase 30 did for structured output |
| `perplexity`, `perplexity_router`, `qwen`, `ollama` | fallback only |
| Sarvam (translation, speech), the typed-decision provider | not applicable: their calls are not `LLMRequest` chat calls |

Embedding providers:

| Embedding provider | Decision |
|---|---|
| `GeminiEmbeddingProvider` (core) | native embedding batch, after O8 and its fixture (B6) |
| `OpenAiEmbeddingProvider` (core, **new in this phase**) | ordinary calls and native embedding batch; it takes a base URL, so an OpenAI-compatible server can use it for calls, and batches there only when declared (B7) |
| `DjlEmbeddingProvider`, `OnnxEmbeddingProvider` (addons) | local: fallback only, nothing to discount |

## 5. The API

All new public types live in a new package `io.github.llm4j.batch` in `ai-agent4j`. The shapes as built in 38a (javadoc and validation left out; members marked with a later sub-phase are not built yet):

```java
// One independent request and the id its result will carry. A batch holds items of one kind only.
public sealed interface BatchItem permits ChatItem, EmbeddingItem {
    String id();                                               // ^[A-Za-z0-9_-]{1,64}$, unique in a batch
    BatchKind kind();                                          // CHAT or EMBEDDING
}
public record ChatItem(String id, LLMRequest request) implements BatchItem { }   // toString shows the id only
public record EmbeddingItem(String id, String text) implements BatchItem { }

// The answer for one item: exactly one per submitted item. The alternatives are nested records.
public sealed interface BatchResult {
    String id();
    record Succeeded(String id, LLMResponse response) implements BatchResult { }
    record Embedded(String id, float[] vector) implements BatchResult { }   // copied in and out; equals by content
    record Failed(String id, BatchError error) implements BatchResult { }   // a category and a message, never a secret
    record Expired(String id) implements BatchResult { }
    record Cancelled(String id) implements BatchResult { }
}

// A submitted batch, small enough to store anywhere; holds no secret, no request text and no item id.
public record BatchHandle(String provider, BatchKind kind, BatchMode mode, List<String> providerIds,
                          Instant submittedAt, int itemCount, List<String> itemIds) {
    public String token();                     // "llm4j-batch.1.…": versioned, without the item ids
    public static BatchHandle parse(String token);
    public BatchHandle withItemIds(List<String> ids);   // give the ids back before reading results
}

public enum BatchMode { NATIVE, CONCURRENT }

public record BatchProgress(boolean ended, int queued, int running, int succeeded, int failed,
                            int expired, int cancelled) { }

// What a provider can do, per kind and model, without a network call.
public record BatchCapability(boolean supported, int maxItems, long maxBytes, Duration window, LocalDate readOn) {
    public static final BatchCapability NONE = ...;
}

// The entry point.
public final class Batches {
    public static Builder builder(LLMClient client);
    public static Builder builder(EmbeddingProvider embeddings);   // embedding batches (R21)

    public BatchHandle submit(List<? extends BatchItem> items);  // returns once the provider has accepted every part
    public BatchProgress progress(BatchHandle handle);
    public List<BatchResult> await(BatchHandle handle);          // poll until ended or past the deadline, then results
    public List<BatchResult> results(BatchHandle handle);        // once ended; one per item, in item order
    public void cancel(BatchHandle handle);

    public List<BatchResult> run(List<? extends BatchItem> items);  // submit and await: the convenience path

    public static final class Builder {
        Builder fallback(Fallback fallback);                   // REFUSE (default) or CONCURRENT
        Builder concurrency(int threads);                      // for CONCURRENT; default 4, 1 to 64
        Builder pollEvery(Duration first, Duration max);       // backoff between progress checks; 30 s, 5 min
        Builder deadline(Duration waitAtMost);                 // from submission; default: the provider's window
        Builder clock(Clock clock);
        Builder sleeper(Sleeper sleeper);                      // io.github.llm4j.ratelimit.Sleeper
        Builder listener(BatchListener listener);
        Builder auditLogger(AuditLogger logger);              // R18, 38f
        Builder keepProviderFiles();                           // B9, 38c
        Batches build();
    }
    public enum Fallback { REFUSE, CONCURRENT }
}

// On BatchProvider (38b): called once with every item before the first part is sent, so a wrapper
// can decide for the whole batch (a budget reserves it all or refuses it). Throwing refuses the batch.
default Prepared prepare(BatchKind kind, List<BatchItem> items) { return Prepared.NOTHING; }
interface Prepared { Prepared NOTHING = () -> {}; void abandon(); } // called when a part is refused

// For wrapper authors (38b): passes every BatchProvider method through.
public abstract class ForwardingBatchProvider implements BatchProvider { ... }
```

A developer uses it like this (Java 17, so `instanceof` rather than a pattern `switch`):

```java
Batches batches = Batches.builder(client)              // the same client the app already has
        .fallback(Batches.Fallback.CONCURRENT)         // say so out loud; the default refuses
        .build();

List<BatchItem> items = cases.stream()
        .map(c -> (BatchItem) new ChatItem(c.id(), judgeRequest(c)))
        .toList();

for (BatchResult r : batches.run(items)) {
    if (r instanceof BatchResult.Succeeded s) record(s.id(), s.response());
    else if (r instanceof BatchResult.Failed f) retryLater(f.id(), f.error());
    else if (r instanceof BatchResult.Expired e) retryLater(e.id(), null);
}
```

Inside, the providers get one optional interface, for chat and embeddings alike, as speech and transcription already do. It works on one part at a time; `Batches` does the planning, splitting, polling and matching:

```java
public interface BatchProvider {                       // implemented by a provider that has a batch API
    String providerName();
    BatchCapability capability(BatchKind kind, String model);
    default void check(BatchItem item) { }             // refuse an item before any part is sent
    default long sizeOf(BatchItem item) { ... }        // bytes, for splitting; an estimate by default
    String submit(BatchKind kind, String model, List<BatchItem> part);   // the provider's id for the part
    BatchProgress progress(String providerId);
    Stream<BatchResult> results(String providerId);
    void cancel(String providerId);
}
```

`LLMClient`, `LLMProvider` and `EmbeddingProvider` each gain one default method, `default Optional<BatchProvider> batchProvider() { return Optional.empty(); }`. `DefaultLLMClient` returns its provider's, wrapped so that `check` applies the checks of an ordinary call (tools, media, and a refusal of grounded requests). The existing `embedBatch(List<String>)` is a **synchronous** call at full price and keeps its meaning; its javadoc points at `Batches` for the provider's batch API, so the two are not confused. A chat item may carry tools, and the model's tool calls come back in the response; a batch never runs a tool loop.

## 6. Requirements

**R1 Items and results.** A `BatchItem` is an id and either an ordinary `LLMRequest` (`ChatItem`) or a text to embed (`EmbeddingItem`); a batch mixing the two is refused. The id must match `^[A-Za-z0-9_-]{1,64}$` (the strictest rule any provider documents) and be unique in the batch; a duplicate, a blank id or a request with streaming or a tool loop asked for is refused before anything is sent, naming the item. `results` returns **exactly one** `BatchResult` per submitted item, in no promised order: an id the provider never answered becomes `Expired` (or `Cancelled` after a cancel), and an id the provider answers that was never submitted is an error, never a result. Ids are the caller's; the library does not put request text in them, because they show in the provider's console.

**R2 A capability the client declares, per model.** `batchProvider()` returns the provider's batch support, and `BatchProvider.capability(kind, model)` answers from data recorded in the repository: supported or not, the size limits, the window and the date the docs were read (`readOn`). **Unknown means not supported**, as in phase 30: a model nobody recorded is not batched natively.

**R3 Splitting.** A list larger than the provider's item or byte limit is split into parts that each fit, submitted in order. The handle keeps every part's provider id. Before the first part is sent, **every** part is checked locally against the provider's documented limits (count, bytes, id rules), so most refusals happen before anything is sent. If the provider still refuses a later part after earlier parts were accepted (a full queue, say), `submit` cancels the accepted parts and throws, so a batch is never left half submitted without the caller knowing (B4).

**R4 Polling and waiting.** `progress` asks the provider, never guesses. `run` polls with an increasing interval (default first 30 s, at most 5 min) using the injected `Sleeper` and `Clock`, so tests never wait. When the `deadline` passes, `run` cancels the batch, collects what finished, and returns the rest as `Cancelled`; it never blocks forever. Every HTTP call made while polling has the client's timeout.

**R5 Native or fallback, never silently.** `Batches` uses the native API when the client's `batchProvider()` is present and its capability for **every** item's model says supported. Otherwise:

- with `Fallback.REFUSE` (the default) `submit` throws a `BatchNotSupportedException` that names the provider and model and says how to allow the fallback;
- with `Fallback.CONCURRENT` the items run as ordinary `chat` calls on a bounded pool (`concurrency`, default 4, at most 64), through the same client chain, honouring `RateLimited` waits. The handle records `BatchMode.CONCURRENT`, the listener is told, and the price is the standard one.

A batch never mixes modes. A batch whose items name more than one model of the **same provider** is split into one native batch per model behind one handle (providers bind a batch to one model or endpoint), and B4's all-or-nothing rule holds across those parts; `ClassifierComparison` relies on this. Items for more than one provider are refused: each provider needs its own client (O2, settled).

**R6 Resume after a restart.** A native batch outlives the JVM that submitted it. `BatchHandle.token()` is a short string holding the provider kind, the provider ids, the time, the item count and the mode, and **nothing else**: no key, no request text, no endpoint credential. `Batches.progress`, `results` and `cancel` work on a handle parsed from a token in a new process with a client built for the same provider. A concurrent-mode handle cannot be resumed (its work lived in the old process); `progress` on one says so.

**R7 Decorators: a wrapper that does not know batches hides them.** `MaskingLLMClient`, `BudgetedLLMClient` and every other decorator inherit `batchProvider()`'s default, which is **empty**. So a client chain with an unaware decorator falls back (or refuses), and the fallback runs through `chat`, through that decorator. A decorator exposes its delegate's batch support only by implementing the same guarantee for batches itself. This is the opposite of phase 30's "delegate the capability", on purpose: passing a capability through is safe when the request still goes through the wrapper, and unsafe when it goes around it. A test pins this for each decorator in the repository.

The wrappers in published modules, and what each does (found by `grep "implements LLMClient"` on 2026-12-19; the census test keeps the list current):

| Wrapper | Module | With a batch |
|---|---|---|
| `MaskingLLMClient` | core | batch-aware: masks every item as it masks a call (R8) |
| `BudgetedLLMClient` | core | batch-aware: reserves and charges (R9) |
| `JudgeMeter` | Loom (`loom/eval`) | **batch-aware**: wraps the delegate's `BatchProvider` and adds each read item's usage to the judge's cost, as it does for a call. Without this, `weave eval --batch` could never batch its judges (R11) |
| `ServedModelRecorder` | Loom (`loom/execution`) | **batch-aware**: reports the model the provider says answered each `Succeeded` item |
| `LlmCallCounter` | eval4j (`eval/optimize`) | **batch-aware**: counts one call per item **before** the submit, so the optimizer's call budget refuses a batch that would exceed it instead of finding out afterwards |
| `RoutingLLMClient` | core (`routing`) | hides batches in this phase (R17) |
| `DefaultLLMClient` | core | not a wrapper: returns its provider's `BatchProvider` when the provider implements one |

Test doubles (`DemoLLMClient`, `ScriptedClient`, `FakeJudge`, Loom's `Transcript`) and the examples' wrappers (`MeteredLLMClient` in `examples/getviral`) keep the empty default; they are not published.

**R8 PII masking.** `MaskingLLMClient` implements `batchProvider()` by masking every item's request before the delegate checks, sizes or submits it, exactly as it masks a call, with one masking report per item. Its results pass through unchanged.

*Amended while building 38b (2026-12-19).* This section first said the wrapper would unmask each answer from a placeholder table, kept in a `MaskingStore` across a restart, and fail an item with `MASKING_LOST` when the table was gone (B12). Building it showed the premise does not hold: `MaskingLLMClient` masks **one way**. It replaces a value with a generic label such as `[EMAIL]`, keeps no table and unmasks nothing, for calls as for batches. With no table there is nothing to lose across a restart, so a resumed batch reads exactly as an unresumed one, and an answer holds what the model wrote, as a call's does. `MaskingStore`, `MASKING_LOST` and `maskingLost` are therefore not built. Reversible masking would be a change to masking itself, for calls first; if it is ever added, B12's rule applies to batches unchanged.

**R9 Budgets and prices.**

- Before submitting, `BudgetedLLMClient` estimates **every** item as it does a call and reserves the whole batch from each applicable budget at the batch price. If the batch does not fit, **nothing** is submitted: no partial batch (B3).
- As results are read, each item is charged its reported usage and its share of the reservation is released; `Expired` and `Cancelled` items release theirs and charge nothing, as the providers that say anything about it say they are not billed ▲. A `Failed` item is charged as a failed call is today (its prompt and one call), since providers may bill it.
- `PriceTable` gains an optional batch rate per model (format in B8). With no batch rate, the standard rate is used: the estimate is too high, never too low.
- Calls count against the `calls` dimension one per item.

**R10 Secrets, data and security.**

- Every HTTP call (upload, submit, poll, results, cancel, file delete) resolves the key per request with `SecretRef.resolveFor(host)`, as a call does. A batch holds no resolved key between calls.
- Results are **untrusted model output**, exactly as a call's response; they go through the same checks downstream.
- Where a provider stores input or output **files** (OpenAI, Gemini), the provider deletes them after the results are read, by default, and reports a failed delete through the listener rather than throwing over good results. A builder switch keeps them (B9).
- Batch data stays at the provider longer than a call's (Anthropic keeps results 29 days). The wiki page says so beside each provider, for users with data-retention rules.
- All URLs come from the configured base URL and go through the existing HTTP layer; a results URL returned by the provider is accepted only if it is on the provider's own host (no following a model- or attacker-chosen URL).
- Response sizes are bounded: a results file is streamed line by line with a per-line limit, never read whole into memory.
- No id, error message or log line holds a key or a request's text above the debug level that already allows text.

**R11 The first users.**

- **eval4j:** judges (`judge` package) and `ClassifierComparison` take an optional `Batches`; with one, the judge or classifier calls of a run are submitted together, and the report says the mode and the discount used.
- **`weave eval`:** a `--batch` flag runs the stateless node cases (`NodeCasesEval`: extractors, classifiers, judged assertions) and the judges through `Batches` with `Fallback.CONCURRENT`, prints the mode per provider, and waits with a progress line. Whole-workflow cases still run one at a time (non-goal). `--batch` with `--mock` is allowed and exercises the fallback, so it can be tested without keys.
- The cost estimate `weave eval` prints before a run (phase 22) uses the batch rate when `--batch` will run natively, and says which.
- `weave eval --batch` never submits the same batch twice after a crash (R13). eval4j's judges and `ClassifierComparison` take an optional `BatchCheckpoint` (an interface with `load` and `save` of a handle token, and a file implementation); without one there is no resume, and their javadoc says so.

**R12 Telemetry.** A `BatchListener` receives `submitted(handle)`, `progress(handle, BatchProgress)`, `ended(handle, counts, cost)`, `fallback(reason)`, and `fileDeleteFailed(...)`. Each item read also produces the ordinary per-call charge event and a `ModelCallEvent` marked as batched (R14), so existing dashboards see the spend at the right price. No request or response text is in a batch event.

## 6b. Requirements for the rest of the stack

**R13 A crash never pays twice (Loom: `weave eval --batch` and `batch for each`).** CLAUDE.md: "a retry, resume or rewind must never repeat a send or a payment". A submitted batch is a payment, so it is journaled. For `weave eval --batch` the journal is `.loom/batches/<run>.json`; for `batch for each` it is the run journal, under the step's id (R22). The protocol is the same:

1. **Before** submitting, it writes an intent record: a random **tag**, the provider kind and the item ids, and for `weave eval` the dataset version and the script hash (as `EvalRecord` already keeps). No request text, no key. The batch is submitted carrying the tag in whatever field the provider offers for the caller's own label (O7).
2. **After** the provider accepts, it adds the handle's token to the same record. Both writes are atomic (a temporary file, then a rename).
3. On start, it looks for a record (for `weave eval`, one with the same dataset version and script hash). With a token, it **resumes** that batch and says so, rather than submitting again. With an intent but no token, the crash fell between the submit and the second write, so:
   - where the provider's capability data says it can find a batch by its tag (verified in the provider's live fixture, B6), it lists the provider's recent batches: if the tag is found it **resumes** that batch; if the provider confirms there is none it **submits** normally;
   - otherwise, or if the provider cannot be asked, it **refuses to submit** (B16). `weave eval` exits non-zero, says how to check the provider's console and names `--batch-restart`; a `batch for each` step fails with category `BATCH_STATE_UNKNOWN`, and the host decides with `journal.restartBatch(stepId)`, the way `journal.answer(...)` settles a human wait, so a run on a server never needs a command line.
   `--batch-restart` (or `restartBatch`) cancels a recorded batch if it has a token, then submits a new one.
4. When the results are read and the evaluation is recorded, the batch record is deleted.

A record for another dataset version or script hash is reported, not resumed, and not deleted without `--batch-restart`.

**R14 Call telemetry knows a call was batched (core).** `ModelCallEvent` gains a `batch` component: `null` for an ordinary call, otherwise the `BatchMode` and the handle's provider id. Its old constructor is kept (CLAUDE.md, "When you add a component to a record, keep its old constructor"; `docs/API_COMPATIBILITY.md`). For a batched item, `startedAt` is the submit time and `durationMillis` the time until the result was read; `LatencyRecorder`, `LatencyStats` and `ModelStats` **leave batched events out of latency** and count them separately, so a 24-hour wait is never reported as a slow call. Cost on the event is the cost charged at the batch rate (R9).

**R15 The trace, inspect and Fabric show the truth (Loom, loom-inspect-core, loom-inspect, loom-fabric).**

- `RunTracing` carries the batch marker into the trace event and the OpenTelemetry record as attributes (`llm4j.batch.mode`, `llm4j.batch.id`).
- `loom-inspect-core` keeps batched calls out of latency percentiles and out of the latency-spike incident; they appear as their own row in the tools and models tables.
- `PriceBook` (`loom-inspect-core/.../state/PriceBook.java`), the server's own price parser, is replaced by a call to the core's `PriceTable` parser, so Fabric reads the whole format: search, cache-read, cache-write and the `model@batch` lines of B8. Today `PriceBook` reads only `model = input / output` and refuses any line with more; that gap closes in this phase (B13). One parser then serves the CLI, Fabric and the Spring starter. A call marked native is priced with the model's batch line; without one, at the standard rate, and the page says "standard rate, no batch price set". Cached tokens are priced at the cache rates, batched or not.
- Fabric's Configuration page accepts and checks every line the core's format allows; the price table shows search, cache and batch columns; the simulator gets one scenario with a batch of calls, some expired.
- Loom's `CostEstimator`, which `weave review`, `preflight` and `whatif` use, reads the batch line only where a batch will run (`weave eval --batch`); a workflow run is never estimated at the batch price.

`loom-inspect*` and `loom-fabric` compile against the installed Loom jar, so this requirement is built after R13 and R14 are installed (`make observe-jars`).

**R16 Spring Boot starter.** A property group `llm4j.batch` (`enabled`, default `false`; `fallback`, default `refuse`; `concurrency`; `poll-first`; `poll-max`). With `enabled=true`, the starter registers a `Batches` bean per configured client, built on the **same client chain** the starter already builds, so masking, budgets and the secret store apply (R7 to R10). No bean exists unless asked: opt-in, never surprising. The configuration metadata and the starter's README describe the properties.

**R17 Routing hides batches.** `RoutingLLMClient` chooses a provider per call and fails over on errors. A batch is bound to one provider for hours, so the router keeps the empty default: a batch through a router uses the fallback (each item routed as a call) or is refused. Batch-aware routing (choosing the cheapest provider that batches) is a later question (B14).

**R18 Audit.** `Batches.Builder.auditLogger(AuditLogger)` is optional; with one, submit, cancel and end are written as `AuditEvent`s with the handle, the item count, the mode and the counts, never request text. The Spring starter wires the `llm4j.audit` logger it already configures (B15).

**R19 The editor and `weave doctor`.**

- The VS Code extension's eval plan (`src/tools/tools.ts`, `evalPlan`) gains a batch mode: label "Evaluate at batch price", detail "May take hours; falls back to ordinary calls where a provider has no batch API". `REFERENCE.md` and `CHANGELOG.md` say so. The extension types the same `weave eval --batch` command a user would; it has no batch logic of its own.
- `weave doctor` prints, for each provider a project uses: native batch, fallback, or batch not possible, and whether a batch price line exists.
- The generated command reference gains `--batch` and `--batch-restart` (`make regen`).

**R20 eval4j-report.** The report shows, per run: the mode per provider, how many items ran natively and how many fell back, and the cost at the rate charged beside what it would have cost at the standard rate.

**R21 Embedding batches (core).**

- `EmbeddingItem`s go through `Batches.builder(EmbeddingProvider)`. One result per item: `Embedded` with the vector, or `Failed`, `Expired`, `Cancelled`. Vectors are copied when stored and when returned; a vector of the wrong dimension (`getDimensions()`) is a `Failed` item, not a result.
- `GeminiEmbeddingProvider` returns a `BatchProvider` for embeddings after O8 is settled and its fixture recorded (B6).
- A new **`OpenAiEmbeddingProvider`** in core (`agent/rag/embedding`): `embed`, `embedBatch` (synchronous, the provider's array input) and `getDimensions`, over the shared HTTP layer and Jackson, with the key as a `SecretRef` resolved per request; and a `BatchProvider` for embeddings through OpenAI's batch API on `/v1/embeddings`. It takes a base URL; on another host it batches only when declared (B7). No new dependency.
- Local providers (DJL, ONNX in addons) keep the empty default and use the fallback, which calls `embedBatch` in bounded chunks.
- Fallback, splitting, resume, the journal, provider files, telemetry and audit work as for chat items. Prices: `model@batch` lines with an input rate (output `0`).
- Embedding calls are outside budgets and masking today, batched or not; this phase does not change that (non-goal, O9).

**R22 `batch for each` in Loom.**

```loom
batch for each doc in inbox.documents max 500 timeout 24h {
    extract Invoice from doc -> invoices[doc.id] on_failure {
        note "Could not read {doc.id}: {_error}"
    }
}
```

- **Body.** Exactly **one** stateless step: an `extract`, or an `intentclassify` on a chat model, storing into the map form `-> results[key]`, with its own per-item `retry` and `on_failure`. Anything else in the body (an agent, `delegate`, a tool, `human_prompt`, a second step, `alt`) is a load error naming the line. Several steps are written as several `batch for each` loops in a row (B11).
- **`max N` is required.** A batch is money committed at once, so the bound of the existing `for each ... max` (and its `on_too_many`) is mandatory, not a review warning.
- **Checked before it runs.** `weave check` reads the provider's batch capability offline, as it already does for grounding. A step whose provider and model cannot batch natively is an **error** unless the loop says `fallback concurrent` (B2 in the language). `weave review` shows the step's cost at the batch rate, or the standard rate with the reason.
- **Waiting.** The step polls with backoff until the batch ends or `timeout` passes, holding its process; its intent, tag and token are in the run journal (R13), so a crashed or redeployed run resumes the same batch and never submits it twice. When `timeout` passes, the batch is cancelled and each unfinished item goes to its `on_failure` with `_error` "expired" or "cancelled". A finished batch step replays from the journal like any step.
- **Guarantees.** The run's budget reserves the whole batch (B3, R9); `pii: mask` on the extractor masks every item (R8); `retry` on an item resubmits failed items as one smaller batch, bounded by the retry count; `cancel` on a started workflow (phase 33) cancels the provider batch; `supervise` sees the step's progress.
- **Trace and tools.** Trace events `batch_submitted`, `batch_progress` and `batch_ended` (counts, mode, cost; never item text), and each item's `extract_end` or `intentclassify_end` marked batched. `weave graph` draws the loop as a `for each` labelled "batch" (no new node kind, so `graph-render` is unchanged). `weave test` scripts the step like the unbatched one; `weave eval --mock` gives well-formed values without a provider; `weave capture` and `weave why` treat each item as its own step. `weave audit` treats the step like its unbatched form.
- **What changes together** (CLAUDE.md): `LOOM_GUIDE.md` (its `loom` blocks are parse-tested), `LOOM_PROMPT.md`, `docs/guide/06-build-the-workflow.md`, the VS Code grammar and snippets, a CTK scenario, the `llm4j-workflow-guide` and `llm4j-workflow-patterns` skills, and `RepositoryScriptsTest` and `ToolKindCharacterizationTest` rows for any new script.

## 6c. Every module of the stack

| Module | Affected | What, or why not |
|---|---|---|
| `ai-agent4j` (core) | yes | the batch API, providers, budgets, prices, masking (R1 to R10), telemetry (R14), audit (R18), routing (R17), embedding batches and the new `OpenAiEmbeddingProvider` (R21) |
| `ai-agent4j-addons` | no code change | its DJL and ONNX embedding providers are local and use the fallback (R21); its vector stores are unaffected |
| `ai-agent4j-tools`, `tools/extras/*` | no | tools are called by agents, which cannot be batched |
| `eval4j` | yes | judges, `ClassifierComparison`, `LlmCallCounter`, `BatchCheckpoint` (R7, R11) |
| `eval4j-report` | yes | R20 |
| `ai-agent4j-loom` | yes | `weave eval --batch` and its journal (R11, R13), `batch for each` (R22), `JudgeMeter` and `ServedModelRecorder` (R7), the trace (R15), `CostEstimator` (R15), `weave doctor` (R19) |
| `loom-inspect-core`, `loom-inspect`, `loom-fabric` | yes | R15 |
| `loom-maven-plugin` | no | its only goal is bindgen; it runs no evaluation |
| `ctk` | yes | a scenario for `batch for each` (R22) |
| `vscode-loom` | yes | R19; grammar and snippets for `batch for each` (R22) |
| `graph-render` | no | `batch for each` is drawn as a labelled `for each`, not a new node kind |
| `llm4j-spring-boot-starter` | yes | R16, R18 |
| `engram`, `examples/*`, `apps/*` (not published) | no | possible users later (bulk generation in `apps/businessdrive` is a natural one), not part of this phase |
| `.claude/skills` | yes | docs only (VERIFICATION §5) |

## 7. Decisions (all taken by the owner, 2026-12-19)

| # | Decision | Taken |
|---|---|---|
| B1 | One optional `BatchProvider` interface and a `Batches` entry point in core, not methods on `LLMClient` that every implementor must think about. | as proposed |
| B2 | **The fallback is opt-in.** `Fallback.REFUSE` is the default, so nobody is charged the full price while believing they get the batch price. `weave eval --batch` opts in and prints the mode; in a script, `fallback concurrent` on the loop. | as proposed |
| B3 | A budget reserves the whole batch up front and refuses the whole batch if it does not fit. No partial submission. | as proposed |
| B4 | A split batch is all or nothing at submission, **and every part is checked locally against the documented limits before the first is sent**; if the provider still refuses a part, the accepted parts are cancelled. | proposed, with the pre-check added |
| B5 | Build order by **reach**: the core with a fake provider, then the wrappers and budgets, then the OpenAI-style batch format (OpenAI, and the format the generic kind and probably xAI and Kimi reuse), then Gemini and Anthropic as equals, then xAI after O1. No provider is ranked for any other reason, and each meets the same bar (B6). | **changed** by the owner: the draft put Anthropic first |
| B6 | A provider is switched on only after (a) a `MockWebServer` test pins every request it sends, (b) a real batch recorded through its whole life, one item made to fail, and (c) its docs read again, the date stored in its capability data. A provider without a working key stays on the fallback until then. | as proposed |
| B7 | `openai_compatible` stays on the fallback; a user can declare OpenAI-style batch support in the dialect builder (`batch(BatchCapability)`). The same holds for the new `OpenAiEmbeddingProvider` on another host. | as proposed |
| B8 | Batch prices in `prices.properties` as a second line per model, `model@batch = input / output [/ searches [/ cache read [/ cache write]]]`, rather than a multiplier. Both the core and Fabric read it, through one parser (B13). | as proposed |
| B9 | Input and output files at the provider are deleted after the results are read, unless the builder says `keepProviderFiles()`; a failed delete is reported, not thrown. | as proposed |
| B10 | **Embeddings are in scope**: `EmbeddingItem`, `BatchProvider` for embeddings, native for Gemini (after O8) and a **new `OpenAiEmbeddingProvider`**; local providers fall back. Budgets and masking for embedding calls stay a follow-up (O9). Images stay out. | **changed** by the owner: the draft left embeddings out |
| B11 | **`batch for each` is added to Loom in this phase** (R22): one stateless step per loop, `max` required, checked offline, polled with its state in the run journal. | **changed** by the owner: the draft added no syntax |
| B12 | A masked batch keeps its placeholder table in a `MaskingStore` (Loom: the run journal); without one, a resumed masked item fails with `MASKING_LOST` and never returns placeholders as data. | **changed** by the owner: the draft returned masked text. **Moot in 38b**: masking is one way and keeps no table (R8), so there is nothing to store or lose |
| B13 | Fabric's `PriceBook` reuses the core's `PriceTable` parser: batch, search and cache rates, one format everywhere. | **changed** by the owner: the draft added the batch line only |
| B14 | `RoutingLLMClient` hides batches in this phase (R17); batch-aware routing is a later idea. | as proposed |
| B15 | Batch submit, cancel and end are audited when an `AuditLogger` is given (R18); the Spring starter wires its existing one, and `batch for each` uses the run's audit path. | as proposed |
| B16 | After a crash between submit and saving the token, look the batch up by its tag where the provider allows it (resume if found, submit if confirmed absent); otherwise refuse, with `--batch-restart` in `weave eval` and `journal.restartBatch(stepId)` in workflows (R13, O7 settled). | proposed, with the tag lookup added |

## 8. Open questions

- **O1 xAI.** The discount, the window, the limits, the models that take batches and the results format were not confirmed from xAI's own pages. A fixture settles them; until then xAI is on the fallback.
- **O2 Mixed models.** *Settled:* split by model, same provider only (R5).
- **O3 Service tiers.** OpenAI's discounted 2 h and 8 h background windows, and similar flex tiers, are a per-call setting with lower discounts and shorter waits. Should a later phase add a `ServiceTier` to `LLMRequest`? Out of scope here.
- **O4 Masking across a restart.** *Settled:* fail closed, with the table kept in a `MaskingStore` or the run journal (B12, R8). *Moot in 38b:* masking keeps no table, so a restart changes nothing (R8).
- **O5 Caching inside a batch.** Anthropic and Gemini are reported to apply prompt-cache rates inside a batch, Groq not. The cost estimate assumes no cache hits; the charge uses the usage the provider reports. Confirm from fixtures.
- **O6 Expired items' billing.** "Not billed" is from a secondary source for Anthropic and not stated for the others. Confirm per provider; if any provider bills expired items, R9 charges them for that provider.
- **O7 Finding a batch after a crash between submit and journal.** *Settled as a design* (B16): look the batch up by a tag. Still to confirm per provider in its live fixture: which field carries the tag (OpenAI's `metadata` is believed to; Gemini's display name may; Anthropic and xAI not checked) and whether recent batches can be listed by it. A provider where this is not confirmed refuses.
- **O8 Gemini embedding batches.** Whether Gemini's batch mode accepts embedding requests, and their shape, was not confirmed. Until it is, `GeminiEmbeddingProvider` falls back.
- **O9 Embeddings outside budgets and masking.** `EmbeddingProvider` calls pass through neither `BudgetedLLMClient` nor `MaskingLLMClient`. A follow-up phase should decide how embeddings are budgeted and masked, batched or not.
- **O10 Later ideas, recorded:** several steps per item in `batch for each` (successive rounds); batch-aware routing (B14); image batches; a `ServiceTier` on `LLMRequest` (O3).
