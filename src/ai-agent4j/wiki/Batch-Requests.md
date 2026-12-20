# Batch requests: many calls, sent once, answered later

Most providers take a list of requests as one **batch**, answer it within a window (usually 24 hours) and charge about half the price of ordinary calls. That suits work nobody waits for: summarising a backlog, labelling a dataset, running an evaluation, embedding a corpus. llm4j gives every provider's batch API **one shape**: you hand `Batches` a list of items, and you get back exactly one result per item, in the order you gave them.

> **Status.** The contract is *supported*: the items and results, `Batches` (submit, poll, wait, resume from a token, cancel), splitting a large list to the provider's limits, the checks before anything is sent, and the opt-in fallback to ordinary calls, for chat and for embeddings. The providers' own batch APIs (OpenAI's format, OpenAI Responses and embeddings, Anthropic, Gemini and xAI) are *experimental*: built and tested against stand-in servers; xAI's is switched on for the Grok 4 family after a recorded batch, and the others are used when you declare them (see [Providers](#providers)). Without one, a batch is refused, or runs as ordinary calls if you opt in. PII masking, budgets and batch prices apply to batches (*supported*, see [Wrappers](#wrappers)), and so do call telemetry and audit ([Telemetry and audit](#telemetry-and-audit)); evaluations (eval4j's judges and classifier comparison, `weave eval --batch`, see [Evaluations](#evaluations)) are *experimental*; Loom's `batch for each` is *experimental* (see [In a Loom workflow](#in-a-loom-workflow)). Pricing and display on the live run page and Fabric, the Spring Boot bean, the editor's batch evaluation and `weave doctor`'s report are *experimental* (see [Watching, Spring, the editor and doctor](#watching-spring-the-editor-and-doctor)). The design is [phase 38](../../../docs/specs/38-batch-requests/DESIGN.md).

## Items

An item is one request with an id you choose. The id is how you match a result to its request, so it must be unique in the batch: 1 to 64 letters, digits, `_` or `-`.

```java
List<BatchItem> items = List.of(
        new ChatItem("review-1", LLMRequest.builder().model("my-model")
                .addUserMessage("Summarise this review in one line: ...").build()),
        new ChatItem("review-2", LLMRequest.builder().model("my-model")
                .addUserMessage("Summarise this review in one line: ...").build()));
```

A `ChatItem` carries an ordinary `LLMRequest`. An `EmbeddingItem` carries one text to embed (see [Embeddings](#embeddings)). A batch holds one kind only. An item never prints its text: `toString()` shows the id.

## Run and wait

```java
Batches batches = Batches.builder(client).build();
List<BatchResult> results = batches.run(items); // one result per item, in the order given
```

`run` submits the batch, waits for it to end and returns the results. It polls the provider at a growing interval (30 seconds, doubling up to 5 minutes) and never waits past its deadline (see [Settings](#settings)).

Every item gets exactly one result:

| Result | Meaning |
|---|---|
| `BatchResult.Succeeded` | The answer, as an `LLMResponse` |
| `BatchResult.Embedded` | The vector, for an embedding item |
| `BatchResult.Failed` | The provider or the call refused this item; `error()` has an `ErrorCategory` and a message |
| `BatchResult.Expired` | The batch ended and this item was never answered (the provider's window ran out, or it returned nothing for it) |
| `BatchResult.Cancelled` | The batch was cancelled, by you or by the deadline, before this item was answered |

```java
for (BatchResult result : results) {
    if (result instanceof BatchResult.Succeeded ok) {
        System.out.println(ok.id() + ": " + ok.response().getContent());
    } else if (result instanceof BatchResult.Failed failed) {
        System.out.println(failed.id() + " failed: " + failed.error().category());
    } else {
        System.out.println(result.id() + " was not answered"); // Expired or Cancelled
    }
}
```

The provider may return results in any order; `Batches` puts them back in yours. A result for an id that was not sent, or two results for one id, is a `BatchProtocolException`: llm4j never guesses which answer belongs to which request.

## Submit now, collect later

A batch can take hours. Submit it, keep its token, and come back from another process or after a restart:

```java
BatchHandle handle = batches.submit(items);
String token = handle.token(); // keep it with your job: no item text, no key
```

```java
BatchHandle again = BatchHandle.parse(token).withItemIds(List.of("review-1", "review-2"));
if (batches.progress(again).ended()) {
    List<BatchResult> results = batches.results(again);
}
```

The token says which provider holds the batch, its ids there, when it was sent and how many items it has. It holds no item text, no item ids and no key, so it can be stored with the job. Because it holds no item ids, give them back with `withItemIds` before reading results (in the order you submitted them). A token can only be read through a client for the same provider. `cancel(handle)` cancels a batch that is still running; its unanswered items come back `Cancelled`.

## Checked before anything is sent

A batch is all or nothing. Before the first request leaves the process, `Batches` checks every item:

- the ids are valid and unique, and the items are all of one kind;
- the provider has a batch API for each model the items name (a batch can mix models of the same provider; it is sent as one part per model, under one handle);
- each item passes the checks an ordinary call would: through `DefaultLLMClient`, tools the provider cannot call and media the model cannot take are refused, and so is a request with [web-search grounding](Web-Search-Grounding.md), which is not sent in a batch;
- no single item is larger than the provider allows.

A list larger than the provider takes in one batch (by count or by size) is split into parts. If the provider refuses a later part, the parts it already accepted are cancelled and the error says which part failed and what was cancelled: you never pay for half a batch you did not mean to send.

## Refused unless you opt in

When the client has no batch API for a model, the batch is refused:

```java
Batches strict = Batches.builder(localClient).build();
strict.submit(items); // BatchNotSupportedException: names the model and how to opt in
```

A client wrapped in something that does not know batches also has no batch API: passing the provider's batch API through would let a batch go around the wrapper. PII masking and budgets know batches; a router does not (see [Wrappers](#wrappers)).

To run the items anyway, as ordinary calls at the ordinary price, say so:

```java
Batches anyway = Batches.builder(localClient)
        .fallback(Batches.Fallback.CONCURRENT) // full price, ordinary calls, at most 4 at a time
        .concurrency(4)
        .build();
List<BatchResult> answers = anyway.run(items);
```

The fallback runs the items through the same client, so every wrapper applies. It runs at most `concurrency` calls at a time (1 to 64, default 4). When a call is rate limited with a known reset time, it waits for it, up to 5 minutes and up to 3 times per item; past that the item is `Failed` with `RATE_LIMITED`. A fallback batch lives in this process: its handle cannot be resumed elsewhere.

## Wrappers

The wrappers that change or meter what is sent apply to a batch exactly as to a call. A wrapper that does not know batches hides the batch API, so a batch through it is refused, or runs as ordinary calls through the wrapper if you opt in. A test lists every client wrapper in the repository and fails when a new one neither knows batches nor hides them.

| Wrapper | What it does to a batch |
|---|---|
| `MaskingLLMClient` | Masks every item before it is sent, as it masks a call: an email becomes `[EMAIL]`. Masking is one way, so the answers come back as the model wrote them. The provider's checks and size limits see the masked item |
| `BudgetedLLMClient` | Holds the budget for **every item** before the first part is sent: if the budget cannot cover them all, the whole batch is refused and nothing is sent. Each item is charged when its result is read, at the batch price (below); an item that expires or is cancelled gives its share back; a failed item is charged its prompt and one call |
| `RoutingLLMClient` | Hides batches: a route picks a provider per call, and a batch is sent to one provider |
| eval4j's `LlmCallCounter` | Counts one call per item, before each part is sent |
| Loom's judge meter and served-model recorder | Count a batch's answers like calls, and note the model each answer came from |

Put masking outside the budget, as for calls, so the budget holds back for the masked text that is really sent.

### Budgets and batch prices

A batch is usually cheaper than calls. Give its price in the price table with an `@batch` line next to the model's ordinary one:

```properties
openai/gpt-4.1       = 2.00 / 8.00
openai/gpt-4.1@batch = 1.00 / 4.00
```

A model with no `@batch` line is priced at its ordinary rate, which never undercharges. Each answer carries its cost in `llm4j.cost` metadata, as a call's does.

Because the budget holds back for every item at once, an item with no `maxTokens` holds back as much as the budget has left, and the second item is refused. **Set `maxTokens` on the items of a budgeted batch.** When the budget can only cover part of an item's `maxTokens`, that item is sent with a smaller `maxTokens`, as a call would be.

A batch read after a restart, from a token, has nothing held back: its answers are charged to the budget as they are read, and are never refused. Reading the same results twice charges once.

## Embeddings

```java
Batches vectors = Batches.builder(embeddingProvider).fallback(Batches.Fallback.CONCURRENT).build();
List<BatchResult> embedded = vectors.run(List.of(
        new EmbeddingItem("doc-1", "The first text"),
        new EmbeddingItem("doc-2", "The second text")));
float[] first = ((BatchResult.Embedded) embedded.get(0)).vector();
```

`Batches.builder(EmbeddingProvider)` takes the same items as `EmbeddingItem`s. Without a native batch API and with the fallback, it sends them through `embedBatch` in chunks of 16, and checks that each vector has the provider's dimensions (a wrong one is a `Failed` item, never a result). `EmbeddingProvider.embedBatch` itself stays what it was: one synchronous call at the ordinary price.

## Providers

A provider's batch API is used only when it has been switched on. It is switched on after three checks: a test against a stand-in server, a real batch recorded against the provider, and a fresh read of its documentation. xAI's is switched on; for the others you declare it yourself, with the limits in `BatchLimits` (read from each vendor's documentation on the date they carry):

```java
LLMClient openai = new io.github.llm4j.DefaultLLMClient(
        io.github.llm4j.provider.openai.OpenAiCompatibleProvider.of(
                io.github.llm4j.provider.openai.Dialect.OPENAI.withBatch(BatchLimits.OPENAI), config));
LLMClient claude = new io.github.llm4j.DefaultLLMClient(
        new io.github.llm4j.provider.anthropic.AnthropicProvider(config).withBatch(BatchLimits.ANTHROPIC));
LLMClient gemini = new io.github.llm4j.DefaultLLMClient(
        new io.github.llm4j.provider.google.GoogleProvider(config).withBatch(BatchLimits.GEMINI));
```

| Provider | How llm4j sends a batch | Switched on |
|---|---|---|
| OpenAI chat completions (`Dialect.OPENAI`) and any server that speaks its batch format (`Dialect.withBatch`) | Uploads the items as one JSONL file, creates the batch, and streams the output and error files line by line (a line is at most 16 MB). It deletes the uploaded file if the batch is refused, and the input, output and error files once the results have been read | declare it |
| OpenAI Responses (`ResponsesDialect.withBatch`) | The same, on `/v1/responses`. A grounded request is refused before anything is sent | declare it |
| `OpenAiEmbeddingProvider` (`builder(config).batch(BatchLimits.OPENAI)`) | The same, on `/v1/embeddings` | declare it |
| Anthropic (`AnthropicProvider.withBatch`) | Sends the requests in one call and streams the results file. The results address must be on the same host as the API, or it is refused | declare it |
| Gemini (`GoogleProvider.withBatch`) | Sends the requests inline in one call (a batch of at most 20 MB) and reads the answers from the finished operation | declare it |
| xAI (`Dialect.XAI`) | Creates an empty batch named with its tag, then adds the requests to it; if adding them fails, the empty batch is cancelled. Results are read page by page, and a batch is found again by its tag. Only the Grok 4 family (`grok-4…`) is declared | **on** since 2026-12-19, after a batch recorded on `grok-4.20-0309-non-reasoning` |

A provider keeps a batch and its results on its own side for the time its documentation states (OpenAI's files until llm4j deletes them). If your data must not stay with a provider, check that before you send it a batch.

## Settings

```java
Batches watched = Batches.builder(client)
        .pollEvery(Duration.ofMinutes(1), Duration.ofMinutes(10)) // first wait, longest wait
        .deadline(Duration.ofHours(6)) // past it the batch is cancelled; default: the provider's window
        .listener(new BatchListener() {
            @Override
            public void progress(BatchHandle handle, BatchProgress progress) {
                System.out.println((progress.succeeded() + progress.failed()) + " of " + progress.total());
            }
        })
        .build();
```

| Setting | Default | Meaning |
|---|---|---|
| `fallback(Fallback)` | `REFUSE` | `CONCURRENT` runs the items as ordinary calls when there is no batch API |
| `concurrency(n)` | 4 | Calls at once in the fallback, 1 to 64 |
| `pollEvery(first, max)` | 30 s, 5 min | The first wait between polls, doubling up to the longest |
| `deadline(d)` | the provider's window | Counted from submission. Past it, the batch is cancelled; if the provider has not ended it 15 minutes later, its unread items are reported `Cancelled` and its token can still read them later |
| `clock(c)`, `sleeper(s)` | the system's | For tests: no test waits for real |
| `listener(l)` | none | Hears `submitted`, `fallback` (with the reason), `progress`, `ended` and one `call` per chat item, with counts and never an item's text. A listener that throws is logged and ignored |
| `auditLogger(a)` | none | Writes submit, cancel and end to an `AuditLogger` (below) |

## Telemetry and audit

Each chat item read is also a `ModelCallEvent`, heard by the listener's `call`, so the dashboards you already feed see a batch's calls, tokens and cost at the batch price:

```java
Batches audited = Batches.builder(client)
        .listener(new BatchListener() {
            @Override
            public void call(io.github.llm4j.telemetry.ModelCallEvent event) {
                stats.onModelCall(event); // counted as batched, never as latency
            }
        })
        .auditLogger(new io.github.llm4j.audit.FileAuditLogger(dir.resolve("audit.log")))
        .build();
```

The event is marked: `batch()` gives the mode and the provider, `startedAt` is the submit time, and `durationMillis` the wait until the results were read. That wait is a queue, not a slow call, so `StatsAccumulator` counts batched calls in `ModelStats.batched()` and leaves them out of latency. An item that failed, expired or was cancelled is a failed call (`BatchError`, `BatchExpired` or `BatchCancelled`). Each item is heard once, the first time its results are read in a process.

With an `AuditLogger`, the batch writes three conversation events: `BATCH_SUBMITTED`, `BATCH_CANCELLED` and `BATCH_ENDED`. Each holds the provider, the mode, the kind, the item count and the provider's batch ids, and the end adds how many items succeeded, failed, expired or were cancelled. The session id is the first provider batch id. No item's text is ever written. An audit logger that fails is logged and does not stop the batch.

## Never paying twice

A submitted batch is a payment, so a process that crashes must not send it again. `submitOnce` journals it in a `BatchCheckpoint`: before sending, an intent (a random tag, a key for the work and the item ids); once the provider accepts it, its token.

```java
BatchCheckpoint checkpoint = BatchCheckpoint.file(Path.of("work/batch.json"));
BatchHandle handle = batches.submitOnce(items, checkpoint, "dataset-v3");
List<BatchResult> results = batches.await(handle);
checkpoint.clear(); // once the results are safely used
```

Called again after a crash with the same key and items, it resumes the recorded batch and sends nothing. If the crash fell between the submit and saving the token, it asks the provider for a batch with the tag: one found is resumed, and only a provider that is sure there is none lets it be sent again. A provider that cannot tell, or a record for other work, is refused with `BatchStateUnknownException`, and nothing is sent. Check the provider's console, then `batches.restart(checkpoint)` cancels any recorded batch and forgets it. Of the providers, xAI finds a batch by its tag (checked against its live API); OpenAI and Gemini carry the tag but cannot yet be asked; Anthropic has no field for it. The checkpoint holds no request text and no key. The fallback is not journaled: there is no batch to find again.

## Evaluations

- **eval4j judges.** `LlmJudgeCondition.evaluateAll(judgments, JudgeBatch.of(batches))` sends every uncached judge call as one batch and caches each verdict as it is read; see [LLM-as-judge](../../eval4j/docs/LLM-AS-JUDGE.md).
- **Classifier comparison.** `ClassifierComparison.Builder.batched(contender, batch)` runs an `LlmClassifier` contender's calls as one batch. `LlmClassifier.requests` and `result` split a classification into its calls and the reading of their answers, for any caller that sends them another way.
- **`weave eval --batch`.** The node cases' model calls (extractors and evaluators) go as one batch per model: their calls are collected, sent, and the answers fed back to the cases. A model with no batch API runs as ordinary calls, and the command says which. Each batch is journaled under `.loom/batches/<script>/` beside the script, so a crashed run resumes it; a run whose dataset or script changed is refused until `--batch-restart`. Whole-workflow cases still run one at a time. With `--mock` nothing is asked, so nothing is batched.
- **The report.** Each `JudgeBatch` is noted in the eval4j run, and the report shows a table of batches: provider, mode, calls, answered, the charge and what the calls would have cost at the standard rate.

## In a Loom workflow

A Loom script sends one stateless step for every item of a list as one batch with `batch for each`:

```loom
batch for each doc in inbox.documents max 500 timeout 24h fallback concurrent {
    extract Invoice from doc.text -> invoices[doc.id] on_failure { note "Could not read {doc.id}: {_error}" }
}
```

The body is one `extract` or chat `intentclassify` stored by key, and `max` is required. The batch goes through the step's own metered client, so budgets and masking apply as above, and it is journaled in the run journal with the same protocol as `submitOnce`: a resumed run reuses it, and a run that cannot tell whether it was sent fails with `batch_state_unknown` until the host calls `journal.restartBatch(stepId)`. Without `fallback concurrent`, a model whose provider cannot batch by default (`BatchCapabilities.of(kind, model)`) is refused when the script loads. The language reference is the [Loom guide](../../loom/ai-agent4j-loom/LOOM_GUIDE.md#batch-for-each).

## Watching, Spring, the editor and doctor

- **The trace and the run page.** A batched call carries `batch_mode` (`native` or `concurrent`), `batch_provider` and `batch_id` in the trace, and `llm4j.batch.mode` and `llm4j.batch.id` on its OpenTelemetry span. The live run page and Fabric put batched calls in their own row of the models table (`<model> (batch)`), keep their queue wait out of latency and out of the latency-spike incident, and price a native one at its `@batch` line; with none, at the standard rate, and the row says "standard rate, no batch price set". Fabric reads the same price lines as the core; see [Fabric server](../../../wiki/Fabric-Server.md).
- **Estimates.** `weave review`, `preflight` and `whatif` never use a batch price, because a loop may fall back to ordinary calls: their estimate is too high for a batch, never too low.
- **Spring Boot.** `llm4j.batch.enabled=true` adds one `Batches` bean over the same client chain as the `LLMClient` bean, so budgets and masking apply. `llm4j.batch.fallback` is `refuse` (the default) or `concurrent`; `concurrency`, `poll-first` and `poll-max` match the builder's settings. See the [starter's README](../../spring/llm4j-spring-boot-starter/README.md#batches).
- **VS Code.** Evaluate offers "Evaluate at batch price", which runs `weave eval --batch` with the `loom.observe.maxTokens` cap after asking, because a batch can take hours.
- **`weave doctor`** prints a `Batch` line: for each model an extract or intentclassify step uses, native batch, fallback only or batch not possible, and whether `prices.properties` has its batch price. It warns only when the script has a `batch for each` and its price file lacks the batch line of a model that batches natively.

## Errors

| Exception | When |
|---|---|
| `BatchNotSupportedException` | No batch API for a model, and no fallback; names the models and how to opt in |
| `InvalidRequestException`, `IllegalArgumentException` | An item fails a check; nothing was sent |
| `BatchSubmissionException` | The provider refused a part; the accepted parts were cancelled. The cause is the provider's error |
| `BatchProtocolException` | The provider answered with an unknown id or two results for one id |
| `BatchStateUnknownException` | `submitOnce` cannot tell whether a batch was already sent, or its checkpoint is for other work; nothing was sent |

All are `LLMException`s.

## For provider authors

A provider offers batches by returning a `BatchProvider` from `LLMProvider.batchProvider()` (or `EmbeddingProvider.batchProvider()`). It says per kind and model what it supports (`BatchCapability`: the most items and bytes in one batch, the window, and the date the vendor's documentation was read; unknown means not supported), and it submits one part, reports progress, streams results and cancels. `Batches` does the rest: the checks, the splitting, the polling and the matching.

`submit(kind, model, part, tag)` carries the caller's tag, or null. Store it where the API keeps a label of yours, and answer `find(tag)` with `Lookup.Found`, `Lookup.ABSENT` (only when you are sure) or `Lookup.UNKNOWN` (the default).

Before the first part is sent, `Batches` calls `prepare(kind, items)` once with every item, and calls `abandon()` on what it returned when a part is refused. A wrapper that must decide for the whole batch (a budget) does it there; a provider can ignore it. To write a wrapper of a `BatchProvider`, extend `ForwardingBatchProvider`, which passes every method through, and override what the wrapper changes.
