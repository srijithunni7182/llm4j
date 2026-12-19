# Phase 38 design: batch requests

Status: **draft for review** (written 2026-12-19, amended the same day after a review against every module of the stack, §6b and §6c; the decisions B1 to B16 are proposals for the owner). Layer: core (`ai-agent4j`: a batch API, the providers, budgets, prices, masking, call telemetry), eval4j and eval4j-report, Loom (`weave eval`, `weave doctor`, the trace), loom-inspect-core, loom-inspect and loom-fabric (cost and latency of batched calls), the Spring Boot starter, the VS Code extension, docs. No change to the Loom language.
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

Non-goals:

- **Agents and whole workflows.** A tool-calling agent's next turn depends on its last one, so its calls cannot be submitted together. Only independent single calls are batched.
- Streaming (a batch has no stream).
- Embedding and image batches. The request types differ; the same design can take them later (B10).
- OpenAI's discounted background windows on the Responses API (2 h and 8 h, reported at 30% and 40% off) and other "flex" tiers. They are a per-call service tier, not a batch, and belong with a later service-tier setting (O3).
- New Loom syntax such as a batched `for each` (B11).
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

What all the native APIs share, and what the design relies on:

- each request carries a **caller-chosen id** that comes back with its result; results may arrive in **any order**;
- each request can **fail on its own** (an error per item) while the batch succeeds;
- requests not run within the window **expire**; a batch can be **cancelled**, and already finished items keep their results;
- results are fetched **after** the batch ends, from a place that is kept for a limited time.

## 4. Every provider the repository serves

| Provider kind in the repo | Decision |
|---|---|
| `anthropic` | native batch (the first provider built, B5) |
| `openai` (chat), `openai` with `api: responses` | native batch, through a JSONL file |
| `google` | native batch, inline up to the documented size, then a file |
| `xai` | native batch once its fixture settles the shape and the models (B6) |
| `kimi` (preview vendor) | off until a fixture exists, as for every preview vendor |
| `openai_compatible` (generic: Groq, Together, Mistral, DeepSeek, vLLM, …) | **fallback by default.** A user who knows their server takes OpenAI-style batch files can say so in the dialect builder (B7), as phase 30 did for structured output |
| `perplexity`, `perplexity_router`, `qwen`, `ollama` | fallback only |
| Sarvam (translation, speech), the typed-decision provider | not applicable: their calls are not `LLMRequest` chat calls |

## 5. The API

All new public types live in a new package `io.github.llm4j.batch` in `ai-agent4j`. Sketch (javadoc and validation left out):

```java
// One independent request and the id its result will carry.
public record BatchItem(String id, LLMRequest request) { }   // id: ^[A-Za-z0-9_-]{1,64}$, unique in a batch

// The answer for one item: exactly one per submitted item.
public sealed interface BatchResult permits Succeeded, Failed, Expired, Cancelled {
    String id();
}
public record Succeeded(String id, LLMResponse response) implements BatchResult { }
public record Failed(String id, BatchError error) implements BatchResult { }   // error: a category and a message, never a secret
public record Expired(String id) implements BatchResult { }
public record Cancelled(String id) implements BatchResult { }

// A submitted batch, small enough to store anywhere; holds no secret and no request text.
public record BatchHandle(String provider, List<String> providerIds, Instant submittedAt,
                          int itemCount, BatchMode mode) {
    public String token();                     // a stable string form
    public static BatchHandle parse(String token);
}

public enum BatchMode { NATIVE, CONCURRENT }

public record BatchProgress(int queued, int running, int succeeded, int failed, int expired, int cancelled) { }

// What a client can do, answered per model without a network call.
public record BatchCapability(boolean supported, int maxItems, long maxBytes, Duration window, String readOn) {
    public static final BatchCapability NONE = ...;
}

// The entry point.
public final class Batches {
    public static Builder builder(LLMClient client);

    public BatchHandle submit(List<BatchItem> items);          // returns once the provider has accepted every part
    public BatchProgress progress(BatchHandle handle);
    public Stream<BatchResult> results(BatchHandle handle);    // once ended; one per item
    public void cancel(BatchHandle handle);

    public List<BatchResult> run(List<BatchItem> items);       // submit, wait, collect: the convenience path

    public static final class Builder {
        Builder fallback(Fallback fallback);                   // REFUSE (default) or CONCURRENT
        Builder concurrency(int threads);                      // for CONCURRENT; default 4, bounded
        Builder pollEvery(Duration first, Duration max);       // backoff between progress checks
        Builder deadline(Duration waitAtMost);                 // for run(); default: the provider's window
        Builder clock(Clock clock);
        Builder sleeper(Sleeper sleeper);                      // io.github.llm4j.ratelimit.Sleeper
        Builder listener(BatchListener listener);
        Batches build();
    }
    public enum Fallback { REFUSE, CONCURRENT }
}
```

A developer uses it like this:

```java
Batches batches = Batches.builder(client)              // the same client the app already has
        .fallback(Batches.Fallback.CONCURRENT)         // say so out loud; the default refuses
        .build();

List<BatchItem> items = cases.stream()
        .map(c -> new BatchItem(c.id(), judgeRequest(c)))
        .toList();

for (BatchResult r : batches.run(items)) {
    switch (r) {
        case Succeeded s -> record(s.id(), s.response());
        case Failed f    -> retryLater(f.id(), f.error());
        case Expired e   -> retryLater(e.id(), null);
        case Cancelled c -> { }
    }
}
```

Inside, the providers get one optional interface, as speech and transcription already do:

```java
public interface BatchProvider {                       // implemented by a provider that has a batch API
    BatchCapability batchCapability(String model);
    List<String> submit(List<BatchItem> items);        // one provider id per part it created
    BatchProgress progress(List<String> providerIds);
    Stream<BatchResult> results(List<String> providerIds);
    void cancel(List<String> providerIds);
}
```

and `LLMClient` gains one default method, `default Optional<BatchProvider> batchProvider() { return Optional.empty(); }`.

## 6. Requirements

**R1 Items and results.** A `BatchItem` is an id and an ordinary `LLMRequest`. The id must match `^[A-Za-z0-9_-]{1,64}$` (the strictest documented rule, Anthropic's) and be unique in the batch; a duplicate, a blank id or a request with streaming or a tool loop asked for is refused before anything is sent, naming the item. `results` returns **exactly one** `BatchResult` per submitted item, in no promised order: an id the provider never answered becomes `Expired` (or `Cancelled` after a cancel), and an id the provider answers that was never submitted is an error, never a result. Ids are the caller's; the library does not put request text in them, because they show in the provider's console.

**R2 A capability the client declares, per model.** `batchProvider()` returns the provider's batch support, and `BatchProvider.batchCapability(model)` answers from data recorded in the repository: supported or not, the size limits, the window and the date the docs were read (`readOn`). **Unknown means not supported**, as in phase 30: a model nobody recorded is not batched natively.

**R3 Splitting.** A list larger than the provider's item or byte limit is split into parts that each fit, submitted in order. The handle keeps every part's provider id. If a later part is refused after earlier parts were accepted, `submit` cancels the accepted parts and throws, so a batch is never left half submitted without the caller knowing (B4).

**R4 Polling and waiting.** `progress` asks the provider, never guesses. `run` polls with an increasing interval (default first 30 s, at most 5 min) using the injected `Sleeper` and `Clock`, so tests never wait. When the `deadline` passes, `run` cancels the batch, collects what finished, and returns the rest as `Cancelled`; it never blocks forever. Every HTTP call made while polling has the client's timeout.

**R5 Native or fallback, never silently.** `Batches` uses the native API when the client's `batchProvider()` is present and its capability for **every** item's model says supported. Otherwise:

- with `Fallback.REFUSE` (the default) `submit` throws a `BatchNotSupportedException` that names the provider and model and says how to allow the fallback;
- with `Fallback.CONCURRENT` the items run as ordinary `chat` calls on a bounded pool (`concurrency`, default 4, at most 64), through the same client chain, honouring `RateLimited` waits. The handle records `BatchMode.CONCURRENT`, the listener is told, and the price is the standard one.

A batch never mixes modes. A batch whose items name more than one model is refused natively (providers bind a batch to one model or endpoint) and is split by model only when the caller asks (O2).

**R6 Resume after a restart.** A native batch outlives the JVM that submitted it. `BatchHandle.token()` is a short string holding the provider kind, the provider ids, the time, the item count and the mode, and **nothing else**: no key, no request text, no endpoint credential. `Batches.progress`, `results` and `cancel` work on a handle parsed from a token in a new process with a client built for the same provider. A concurrent-mode handle cannot be resumed (its work lived in the old process); `progress` on one says so.

**R7 Decorators: a wrapper that does not know batches hides them.** `MaskingLLMClient`, `BudgetedLLMClient` and every other decorator inherit `batchProvider()`'s default, which is **empty**. So a client chain with an unaware decorator falls back (or refuses), and the fallback runs through `chat`, through that decorator. A decorator exposes its delegate's batch support only by implementing the same guarantee for batches itself. This is the opposite of phase 30's "delegate the capability", on purpose: passing a capability through is safe when the request still goes through the wrapper, and unsafe when it goes around it. A test pins this for each decorator in the repository.

The wrappers in published modules, and what each does (found by `grep "implements LLMClient"` on 2026-12-19; the census test keeps the list current):

| Wrapper | Module | With a batch |
|---|---|---|
| `MaskingLLMClient` | core | batch-aware: masks and unmasks (R8) |
| `BudgetedLLMClient` | core | batch-aware: reserves and charges (R9) |
| `JudgeMeter` | Loom (`loom/eval`) | **batch-aware**: wraps the delegate's `BatchProvider` and adds each read item's usage to the judge's cost, as it does for a call. Without this, `weave eval --batch` could never batch its judges (R11) |
| `ServedModelRecorder` | Loom (`loom/execution`) | **batch-aware**: reports the model the provider says answered each `Succeeded` item |
| `LlmCallCounter` | eval4j (`eval/optimize`) | **batch-aware**: counts one call per item **before** the submit, so the optimizer's call budget refuses a batch that would exceed it instead of finding out afterwards |
| `RoutingLLMClient` | core (`routing`) | hides batches in this phase (R17) |
| `DefaultLLMClient` | core | not a wrapper: returns its provider's `BatchProvider` when the provider implements one |

Test doubles (`DemoLLMClient`, `ScriptedClient`, `FakeJudge`, Loom's `Transcript`) and the examples' wrappers (`MeteredLLMClient` in `examples/getviral`) keep the empty default; they are not published.

**R8 PII masking.** `MaskingLLMClient` implements `batchProvider()` by masking every item's request before the delegate submits it and unmasking each `Succeeded` response when it is read. The mapping from placeholders to values is held in memory per handle and is **never** put in the token or sent anywhere. After a restart the mapping is gone, so `results` on a resumed masked batch returns the masked text and says so through the listener; this is documented, not hidden (O4).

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

**R12 Telemetry.** A `BatchListener` receives `submitted(handle)`, `progress(handle, BatchProgress)`, `ended(handle, counts, cost)`, `fallback(reason)`, `fileDeleteFailed(...)` and `maskingLost(handle)`. Each item read also produces the ordinary per-call charge event and a `ModelCallEvent` marked as batched (R14), so existing dashboards see the spend at the right price. No request or response text is in a batch event.

## 6b. Requirements for the rest of the stack

**R13 A crash never pays twice (Loom, `weave eval`).** CLAUDE.md: "a retry, resume or rewind must never repeat a send or a payment". A submitted batch is a payment, so `weave eval --batch` journals it:

1. **Before** submitting, it writes an intent record to `.loom/batches/<run>.json`: the dataset version, the script hash (as `EvalRecord` already keeps), the provider kind and the item ids. No request text, no key.
2. **After** the provider accepts, it adds the handle's token to the same record. Both writes are atomic (a temporary file, then a rename).
3. On start, `weave eval --batch` looks for a record with the same dataset version and script hash. With a token, it **resumes** that batch and prints that it did, rather than submitting again. With an intent but no token (the crash fell between the submit and the second write), the provider may or may not have accepted the batch, so it **refuses to submit**, says so and says how to check the provider's console. `--batch-restart` cancels a recorded batch (if it has a token) and submits a new one; the user says so explicitly.
4. When the results are read and the evaluation is recorded, the batch record is deleted.

A record for another dataset version or script hash is reported, not resumed, and not deleted without `--batch-restart`.

**R14 Call telemetry knows a call was batched (core).** `ModelCallEvent` gains a `batch` component: `null` for an ordinary call, otherwise the `BatchMode` and the handle's provider id. Its old constructor is kept (CLAUDE.md, "When you add a component to a record, keep its old constructor"; `docs/API_COMPATIBILITY.md`). For a batched item, `startedAt` is the submit time and `durationMillis` the time until the result was read; `LatencyRecorder`, `LatencyStats` and `ModelStats` **leave batched events out of latency** and count them separately, so a 24-hour wait is never reported as a slow call. Cost on the event is the cost charged at the batch rate (R9).

**R15 The trace, inspect and Fabric show the truth (Loom, loom-inspect-core, loom-inspect, loom-fabric).**

- `RunTracing` carries the batch marker into the trace event and the OpenTelemetry record as attributes (`llm4j.batch.mode`, `llm4j.batch.id`).
- `loom-inspect-core` keeps batched calls out of latency percentiles and out of the latency-spike incident; they appear as their own row in the tools and models tables.
- `PriceBook` (`loom-inspect-core/.../state/PriceBook.java`), the server's own price parser, accepts the `model@batch = input / output` line of B8 and prices a call marked native with it. Today `PriceBook` reads only `model = input / output` and the core reads cache and search rates too; this phase adds the batch line to both and does **not** widen the older difference (B13). Without a batch line, a native call is priced at the standard rate and the page says "standard rate, no batch price set".
- Fabric's Configuration page accepts and checks the batch line like the others; the price table shows a batch column; the simulator gets one scenario with a batch of calls, some expired.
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

## 6c. Every module of the stack

| Module | Affected | What, or why not |
|---|---|---|
| `ai-agent4j` (core) | yes | the batch API, providers, budgets, prices, masking (R1 to R10), telemetry (R14), audit (R18), routing (R17) |
| `ai-agent4j-addons` | no | its vector stores and embedding providers are not `LLMRequest` calls; embedding batches are out of scope (B10) |
| `ai-agent4j-tools`, `tools/extras/*` | no | tools are called by agents, which cannot be batched |
| `eval4j` | yes | judges, `ClassifierComparison`, `LlmCallCounter`, `BatchCheckpoint` (R7, R11) |
| `eval4j-report` | yes | R20 |
| `ai-agent4j-loom` | yes | `weave eval --batch` and its journal (R11, R13), `JudgeMeter` and `ServedModelRecorder` (R7), the trace (R15), `CostEstimator` (R15), `weave doctor` (R19) |
| `loom-inspect-core`, `loom-inspect`, `loom-fabric` | yes | R15 |
| `loom-maven-plugin` | no | its only goal is bindgen; it runs no evaluation |
| `ctk` | no | no language change, so no new scenario |
| `vscode-loom` | yes | R19 |
| `graph-render` | no | no new node or edge kind |
| `llm4j-spring-boot-starter` | yes | R16, R18 |
| `engram`, `examples/*`, `apps/*` (not published) | no | possible users later (bulk generation in `apps/businessdrive` is a natural one), not part of this phase |
| `.claude/skills` | yes | docs only (VERIFICATION §5) |

## 7. Decisions proposed for the owner

| # | Decision |
|---|---|
| B1 | One optional `BatchProvider` interface and a `Batches` entry point in core, not a method on `LLMClient` that every implementor must think about. |
| B2 | **The fallback is opt-in.** `Fallback.REFUSE` is the default, so nobody is charged the full price while believing they get the batch price. `weave eval --batch` opts in and prints the mode. |
| B3 | A budget reserves the whole batch up front and refuses the whole batch if it does not fit. No partial submission. |
| B4 | A split batch is all or nothing at submission: if a part is refused, the accepted parts are cancelled. |
| B5 | Build order: core with a fake provider, then decorators and budgets, then Anthropic (inline JSON, simplest), then OpenAI (files), then Gemini, then xAI. Each provider only after its fixture (B6). |
| B6 | A provider is switched on only after (a) a `MockWebServer` test pins every request it sends, and (b) a fixture recorded from the real API shows a whole batch's life: submit, progress, results, one failed item. The documentation is read again before each provider is switched on, and the date stored in its capability data. |
| B7 | `openai_compatible` stays on the fallback; a user can declare OpenAI-style batch support in the dialect builder (`batch(BatchCapability)`). The repository does not guess for Groq, Together or Mistral. |
| B8 | Batch prices in `prices.properties` as a second line per model, `model@batch = input / output [/ searches [/ cache read [/ cache write]]]`, rather than a multiplier: providers do not all discount by the same factor, and some do not stack caching. Both parsers read it: the core's `PriceTable` and the server's `PriceBook` (R15). |
| B9 | Input and output files at the provider are deleted after the results are read, unless the builder says `keepProviderFiles()`. |
| B10 | Embeddings and images are out of scope; `BatchItem` is for `LLMRequest` only. A later phase can add item kinds. |
| B11 | No Loom syntax in this phase. `weave eval --batch` is the only Loom surface. A batched `for each` in workflows is a later question, after real use. |
| B12 | A masked batch resumed in a new process returns masked text and reports `maskingLost` (R8), rather than storing the mapping anywhere. **Open for the owner** (O4). |
| B13 | `PriceBook` learns only the `@batch` line (input and output). Bringing it level with the core's cache and search rates is a separate change, not folded into this phase. |
| B14 | `RoutingLLMClient` hides batches in this phase (R17). |
| B15 | Batch submit, cancel and end are audited when an `AuditLogger` is given (R18); the Spring starter wires its existing one. |
| B16 | `weave eval --batch` refuses to submit when it finds an intent record with no token (R13, step 3), rather than risk paying twice; the user decides with `--batch-restart`. |

## 8. Open questions

- **O1 xAI.** The discount, the window, the limits, the models that take batches and the results format were not confirmed from xAI's own pages. A fixture settles them; until then xAI is on the fallback.
- **O2 Mixed models.** Should `Batches` split a list by model into several native batches on its own, or refuse? Proposed: refuse, with a message, and add a `splitByModel()` switch only if eval4j's comparisons need it.
- **O3 Service tiers.** OpenAI's discounted 2 h and 8 h background windows, and similar flex tiers, are a per-call setting with lower discounts and shorter waits. Should a later phase add a `ServiceTier` to `LLMRequest`? Out of scope here.
- **O4 Masking across a restart.** Is returning masked text after a resume (B12) acceptable, or should the mapping be stored encrypted with `EncryptedFileSecretStore`? Storing it widens what holds personal data, so the proposal is not to.
- **O5 Caching inside a batch.** Anthropic and Gemini are reported to apply prompt-cache rates inside a batch, Groq not. The cost estimate assumes no cache hits; the charge uses the usage the provider reports. Confirm from fixtures.
- **O6 Expired items' billing.** "Not billed" is from a secondary source for Anthropic and not stated for the others. Confirm per provider; if any provider bills expired items, R9 charges them for that provider.
- **O7 Finding a batch after a crash between submit and journal.** OpenAI lets a batch carry `metadata`, so the intent record's id could be put on the batch and the batch found again by listing; whether Anthropic, Gemini and xAI allow the same was not checked. If all do, R13 step 3 can resume instead of refusing.
