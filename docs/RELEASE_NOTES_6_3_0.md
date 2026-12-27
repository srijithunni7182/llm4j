# Release notes: 6.3.0 (unreleased)

Changes since 6.2.0. Each item says what changed for you.

## A resumed send sends what it recorded

A step that changes things wrote "about to send" to the journal under a hash of its arguments. When a resumed run worked the arguments out again and they came out different (a value read at run time, or a text a model wrote), the record was not found: an unknown outcome did not stop the step, a finished call could be made again, and an idempotent receiver got a new key it could not match to the first.

- A `run` of a task that changes things now records the exact arguments, the effect key and the idempotency key before the first try, under the step's own id (`<step>#effect-args`). A retry, a resume and an operator retry send those, under that key. A `use` of a tool that changes things records its arguments the same way, so the tool's effect journal finds the same record.
- The audit log says `task_args_replayed` or `use_args_replayed` when the recorded arguments were used in place of different ones.
- A journal from an earlier version still works: a `run` step finds its effect record by the step and the task, so an unknown outcome still stops it.
- The guide now says how to check whether a send happened before resuming: confirm the lookup's target (the right ID, not a guessed one) and that the same lookup finds an item you know exists, before trusting a "not found". See [LOOM_GUIDE.md](../src/loom/ai-agent4j-loom/LOOM_GUIDE.md), "Failure, retries and crashes".

## Batch requests: the contract (phase 38a)

You can hand llm4j a list of requests and get back exactly one result per request, in your order, through one API for every provider. Providers' batch APIs answer within a window at about half the price of ordinary calls.

- `Batches.builder(client)` (or `builder(embeddingProvider)`) with `ChatItem`s or `EmbeddingItem`s: `run` waits for the results; `submit` returns a `BatchHandle` whose `token()` lets another process or a restart come back with `progress`, `results` and `cancel`. Each result is `Succeeded`, `Embedded`, `Failed`, `Expired` or `Cancelled`.
- Every item is checked, and a large list split to the provider's limits, before anything is sent. If the provider refuses a later part, the parts it accepted are cancelled.
- A client with no batch API is refused by default. `fallback(Batches.Fallback.CONCURRENT)` runs the items as ordinary calls through the same client, a few at a time and waiting out rate limits.
- `LLMClient`, `LLMProvider` and `EmbeddingProvider` gain `batchProvider()`, empty by default. A wrapper that does not override it hides batches, so a batch cannot get around a budget or masking.
- The providers' batch APIs follow in 38c to 38e, evaluations in 38g (below); Loom's `batch for each` comes later. See [Batch requests](../src/ai-agent4j/wiki/Batch-Requests.md).

## Batch requests: masking, budgets and batch prices (phase 38b)

- `MaskingLLMClient` masks every batch item before it is sent, as it masks a call.
- `BudgetedLLMClient` holds the budget for every item before the first part is sent and refuses the whole batch if it cannot. Each item is charged when its result is read, at the model's `@batch` price from the price table (`openai/gpt-4.1@batch = 1.00 / 4.00`), else its ordinary price. Expired and cancelled items give their share back. Set `maxTokens` on the items of a budgeted batch.
- eval4j's `LlmCallCounter` counts one call per item before it is sent; Loom's judge meter counts batched answers at the batch price.
- `RoutingLLMClient` hides batches. A test fails when a new client wrapper neither knows batches nor hides them.
- For wrapper authors: `ForwardingBatchProvider`, and `BatchProvider.prepare(kind, items)`, called once with every item before anything is sent.

## Batch requests: the providers (phases 38c to 38e)

- OpenAI's batch format (a JSONL file, uploaded and read back line by line, and deleted once read) for chat completions, Responses and the new `OpenAiEmbeddingProvider`, and for any `openai_compatible` server that declares it with `Dialect.withBatch`.
- Anthropic's message batches (`AnthropicProvider.withBatch`), Gemini's inline batches (`GoogleProvider.withBatch`), and xAI's add-requests format (`Dialect.BatchFormat.REQUESTS`, for the models its documentation lists).
- `BatchLimits` holds each vendor's documented limits with the date they were read. A provider is switched on once a real batch has been recorded against it: **xAI is on** for the Grok 4 family (recorded 2026-12-19, and its batches are found again by their tag). OpenAI, Anthropic and Gemini stay off until theirs are recorded; until then you declare them.
- `OpenAiEmbeddingProvider`: OpenAI's embeddings (`text-embedding-3-small` by default), one call for many texts with `embedBatch`, and a batch API when declared.

## Batch requests: evaluations, and never paying twice (phase 38g)

- `Batches.submitOnce(items, checkpoint, key)` journals a batch in a `BatchCheckpoint` (an intent before sending, the token after), so a crashed process resumes its batch instead of paying again. When it cannot tell, it refuses with `BatchStateUnknownException`; `Batches.restart(checkpoint)` settles it. xAI finds a batch by its tag; other providers cannot be asked yet.
- eval4j: `LlmJudgeCondition.evaluateAll` sends a run's judge calls as one batch through a `JudgeBatch`; `ClassifierComparison.Builder.batched` does the same for an `LlmClassifier` contender, and its report says what the batch saved.
- `weave eval --batch` sends the node cases' calls as one batch per model (ordinary calls where a model has no batch API), journaled under `.loom/batches/`; `--batch-restart` discards a recorded batch.
- The eval4j report shows a table of the run's batches, with the charge beside the standard rate.

## Batch requests: `batch for each` in Loom (phase 38h)

- `batch for each doc in inbox.documents max 500 timeout 24h { extract Invoice from doc.text -> invoices[doc.id] }` sends one `extract` (or chat `intentclassify`) per item as one provider batch. The body is exactly one such step stored by key, and `max` is required.
- A model whose provider cannot batch is refused when the script loads, unless the loop says `fallback concurrent` (ordinary calls at the standard price). Scripted and mock models run the step like the unbatched loop.
- The batch is journaled under the step's id: a crashed run resumes it, and a run that cannot tell whether it was sent fails with `batch_state_unknown` until the host calls `journal.restartBatch(stepId)`. An item that expired or failed goes to its `on_failure` and is not paid for again.
- The trace has `batch_submitted`, `batch_progress` and `batch_ended`; `weave graph` labels the loop "batch"; the CTK has a `batch_for_each` scenario. The VS Code extension (1.13.0) highlights it and has a snippet.

## Batch requests: Spring, the editor and weave doctor (phase 38j)

- The Spring Boot starter adds a `Batches` bean when `llm4j.batch.enabled=true`, built over the same client chain as the `LLMClient` bean, so budgets and PII masking apply to batched items. `llm4j.batch.fallback` is `refuse` (the default: a model with no batch API fails, nothing is sent) or `concurrent`; `concurrency`, `poll-first` and `poll-max` tune the fallback and the polling.
- In VS Code, Evaluate offers "Evaluate at batch price", which runs `weave eval --batch` with a token cap after asking, because a batch can take hours.
- `weave doctor` prints a `Batch` line: for each model an extract or intentclassify step uses, native batch, fallback only, or batch not possible, and whether `prices.properties` has its batch price.

## Batch requests: the trace, prices, inspect and Fabric (phase 38i)

- A batched call is marked in the trace (`batch_mode`, `batch_id`) and on its OpenTelemetry span (`llm4j.batch.mode`, `llm4j.batch.id`). The live run page and Fabric show batched calls in their own row of the models table and keep their queue wait out of latency and out of the latency-spike incident.
- Fabric reads the whole price format the core reads: `model = input / output [/ searches per 1000 [/ cache read [/ cache write]]]` and `model@batch` lines. Its Configuration page has columns and fields for searches, the prompt cache and the batch price. A native batched call is priced at its batch line; with none, at the standard rate, and the page says "standard rate, no batch price set".
- `PriceTable.parse(text)` reports every wrong line with its number. `PriceTable.load` now refuses a negative price and a model priced twice, where it used to read them.
- The estimate `weave review`, `preflight` and `whatif` give never uses a batch price, even for `batch for each`, because the loop may fall back to ordinary calls.
- The simulator has a `batch-expired` scenario: a batch of six, two expired.

## Batch requests: telemetry and audit (phase 38f)

- Each chat item read is a `ModelCallEvent` marked batched (`batch()`: the mode and the provider), heard by `BatchListener.call`. Its duration is the queue wait, so `StatsAccumulator` counts it in `ModelStats.batched()` and leaves it out of latency.
- `Batches.Builder.auditLogger(AuditLogger)` writes `BATCH_SUBMITTED`, `BATCH_CANCELLED` and `BATCH_ENDED` with counts and ids, never an item's text.

## Batch requests: review fixes (after PR 165)

- A batch create or upload is **no longer retried** by the HTTP layer: a lost reply could have created a second billed batch. `BatchSubmissionException.outcomeUnknown()` says when the reply was lost, and `submitOnce` then keeps its recorded intent so the batch is found by its tag instead of sent again. A clean refusal clears the intent, so a retry is not blocked.
- Cancelling a batch frees its budget reservation; results read afterwards are charged as unreserved. Cancel skips parts that have already ended, and one part refusing does not stop the others.
- xAI: a tagged batch with no requests is skipped when resuming (the add never arrived), instead of being resumed forever.
- The fallback stops waiting and retrying at the deadline and waits at most the grace period for calls in flight.
- A failing budget charge listener is logged, not silent.
- `batch for each` keys its work on the whole request (schema, tools and settings), so a redeployed script never resumes another script's batch.

## Development setup works with the 5.x protobuf plugin

`make setup` failed in the A2A test kit after the protobuf plugin moved to 5.x, which renamed the `protocVersion` setting to `protoc`. The test kit now uses the new name.

## eval4j: a limit on a total, not just on one call

A test that checks each call against a limit misses a limit that is split up: two refunds of 70 on one order each stay under a per-refund limit of 100, and the customer gets 140 back with no approval.

- `AgentResultAssert.hasToolArgumentTotalPerGroupAtMost(tool, amountKey, groupKey, max)` adds up the amount argument of the tool's executed calls for each value of the grouping argument (such as an order id) and fails when any group goes over `max`. Calls that were blocked, rejected or failed are not counted. A call with no numeric amount or no group value fails the check instead of being skipped.
- For one total across the whole run, `extractingToolArgument` already gives you every value to add up. See [Assertions](../src/eval4j/docs/ASSERTIONS.md).

## A lighter core: the OpenAPI tool left it

The core library pulled in 54 jars, about 19 MB, and 44 of them came from the OpenAPI parser that one deprecated class used. They included Guava, two generations of the Swagger libraries, and a Jackson YAML module older than the rest of Jackson.

- **Incompatible for Java users of the old classes.** `OpenAPITool`, `OpenAPIParser`, `OpenAPISpec`, `OpenAPIEndpoint`, `OpenAPIParameter` and `RequestAuth` (`io.github.llm4j.agent.tools.openapi`, deprecated since 6.2.0) are gone, and so is `swagger-parser`. Add `ai-agent4j-tools-openapi` and make one tool per operation with `new OpenApiKind().create(...)`; the before-and-after table is in [OpenAPI Tool](../src/ai-agent4j/wiki/OpenAPI-Tool.md#moving-from-the-old-core-classes). If your application used Guava, Commons IO or Commons Lang without declaring them, declare them now.
- **Loom scripts are unaffected:** `weave` bundles the module, so `use: openapi` works as before.
- **The core is now a 1.2 MB jar plus 13 dependency jars, about 9 MB.** It declares `jackson-dataformat-yaml` and `jackson-datatype-jsr310` itself, at the same version as the rest of Jackson; it used them before but got them, older, through the parser.
- **A test keeps it that way.** `CoreWeightTest` pins the core's direct dependencies, so a new one fails the build until it is named and justified.
- The wiki and the docs no longer show the old core class, and the size they gave (about 440 KB) is corrected.

## A call to a model OpenAI shut down says what to use instead

OpenAI shut down `gpt-5`, `gpt-5-mini`, `gpt-5-nano`, `gpt-5-pro`, `o3` and `o3-pro` on 2026-12-11, and a call to one of them got a bare `404 model_not_found`. The docs, the provider-switching example and the live media test still used `gpt-5-mini`.

- **Retired models fail with a clear message.** `InvalidRequestException: OpenAI shut down gpt-5-mini on 2026-12-11; use gpt-6.1-terra instead (see https://developers.openai.com/api/docs/deprecations)`. On OpenAI's own server the call is refused before anything is sent; behind a gateway at another base URL, the gateway's 404 is explained the same way. The list (`RetiredModels.OPENAI`) holds every chat, reasoning and Codex model OpenAI shut down in 2026, with the replacement OpenAI names, and is updated by hand.
- **New API:** `Vendor.retirement(model)`, `Dialect.retirement(model)` and `ResponsesDialect.retirement(model)` return the `RetiredModel` (shutdown date, replacement, message), and `retiredModels(...)` on both dialect builders declares a list. Nothing existing changed.
- **Loom:** a retired model is a load error that names its replacement, so `weave check` finds it before a run, with or without a key.
- **The examples use current models:** `gpt-6.1-terra` (OpenAI's replacement for `gpt-5-mini`) in the Loom READMEs, the workflow guide, the provider-switching example, the `OpenAiCompatibleProvider` Javadoc, the wiki and the live media test. See [OpenAI-Family-Providers](../src/ai-agent4j/wiki/OpenAI-Family-Providers.md#models-openai-has-shut-down).

## An agent can learn from the people who overrule it

An agent that proposes a decision only ever saw its prompt. When a person overruled it, the ledger recorded the verdict and scored trust from it, but not why, and nothing the agent did changed until someone rewrote the prompt by hand.

- **New: `notebook { file: "notebook/scout.md"  shows: "title, company" }` in an agent** (optional `max_tokens`, default 3000, and `reflect_with: "<model>"`). The agent reads its notes at the start of every call. See [LOOM_GUIDE.md](../src/loom/ai-agent4j-loom/LOOM_GUIDE.md), "Notebooks: Agents That Learn From Feedback".
- **A person who decides differently is asked why**, in one optional question after their answer is saved, so a blind case stays blind. The line goes into the ledger beside the answer (`because`) and counts in no statistic.
- **The agent rewrites its own notes.** `LoomHost.reflect(agent)` shows it its notes and its record from the ledger (rung, epoch, where the person differed and what they said, how they changed its drafts, what was reversed) and keeps what it answers as a new version, unless it is over `max_tokens`. Only the fields `shows:` names reach it, never the mail or pages a run read. `LoomHost.notebook(agent)` gives the notes, every version and `rollback`.
- **New notes are tested before they decide anything.** The notes are part of the agent's identity, so rewritten notes start a new epoch. A decision that says `when the agent changes: test it on past cases` replays recorded cases under them before the first case, and the agent keeps only the rung the replay earns. A replay stops at the proposal, so a send or a payment after the decision never runs again.
- **`LoomHost` can now replay.** `LoomHost.Builder.replayPastCases(true)` honours `test it on past cases` on a host with file persistence; before, a host started a changed agent over. `weave run` already replayed.
- **The record of a new epoch says what the replay found**, for example `test it on past cases: replay r1a1… over 15 past cases: suggest needs 20 cases at a lower bound of 80%; the replay has 15 cases at 79.6%`.
- **New API:** the package `io.github.llm4j.loom.notebook` (`Notebook`, `Meter`, `Reflection`); `LoomHost.notebook`, `LoomHost.reflect`, `LoomHost.Builder.notebooks`, `LoomHost.Builder.replayPastCases`; `HarnessExecutor.setNotebookRoot`, `notebookRoot`, `notebookText`; `AgentIdentity.of(…, String notebook)`; `AgentDef.NotebookConfig`; `LadderEngine.Earned` and the default method `LadderEngine.Inheritance.earned`. Nothing existing changed.
- **The job-scout example learns its rules** instead of being given a second version of its prompts, and considers each opening in a run of its own so every past case can be replayed. See [Job Scout](../src/examples/job-scout/README.md).
