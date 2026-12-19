# Phase 38 test strategy: batch requests

How each requirement of [DESIGN.md](DESIGN.md) is tested, under the rules of [TESTING_STRATEGY.md](../../TESTING_STRATEGY.md): hermetic, deterministic, no real model, no network and no wall-clock waits in the default build. Tests are written first and run red before the code.

## 1. Principle: one result per item, and no guarantee lost on the way

A batch is a long, asynchronous, partly failing process, so three things must hold whatever the provider does:

1. **Every submitted item gets exactly one result**, whatever order, duplicates, gaps or errors come back.
2. **Nothing a call guarantees is weaker for a batch**: budgets, masking, per-host secrets, bounded sizes and telemetry.
3. **Nothing waits for real.** Polling runs on a fake `Clock` and a recording `Sleeper`, so a 24-hour batch is tested in milliseconds.

## 2. Devices

| Device | Used for |
|---|---|
| **`FakeBatchProvider`** (test-only, in core's test sources) | a scriptable provider: accepts or refuses parts, reports progress steps, returns results in any order, with gaps, duplicates, unknown ids, failed and expired items; records every call. Drives R1, R3 to R7 without HTTP |
| **`MockWebServer` per provider** | the exact bytes of every request (upload, create, poll, results, cancel, file delete) and replies recorded from the docs and the fixtures (R2, R10) |
| **Fake `Clock` and recording `Sleeper`** | the backoff sequence, the deadline, cancel on timeout (R4) |
| **Capability table test** | `capability(kind, model)` for a table of providers and model names, including unknown ones; `readOn` present for every supported row (R2) |
| **Decorator census test** | finds every `LLMClient` implementation in the repository's main sources (a fixed list checked against the classpath, as `WeightRuleTest` checks modules) and asserts each either returns empty from `batchProvider()` or is on the reviewed list of batch-aware decorators (R7) |
| **Hand-written fake budget and price table** | reserve-all-or-nothing, per-item charge and release (R9) |
| **Canary PII text** (`privacy.Canary`) | that no canary leaves the process unmasked in any request body the `MockWebServer` sees (R8) |
| **Crash points in `weave eval`** (a fake provider plus a hook that throws at a chosen step, as phase 33's kill-point test does) | a crash before the intent write, between the submit and the token write, and after the token write; then a second run (R13) |
| **`ApplicationContextRunner`** (Spring Boot's test runner) | which beans exist for which `llm4j.batch` properties, and that the bean is built on the masked, budgeted chain (R16) |
| **The extension's TypeScript tests** (`vscode-loom`) | the batch mode of `evalPlan` and the command it types (R19); the grammar and snippets for `batch for each` (R22) |
| **Loom parser, `weave check` and executor tests with a fake batch provider and a `FileRunJournal`** | the rules of `batch for each`, the journal records, kill points inside the step, replay (R22, R13) |
| **A CTK scenario** | `batch for each` behaves the same on every runtime that runs the kit (R22) |
| **Recorded fixtures** (`@Tag("live")`, run by hand with the owner's estimate first) | one small real batch per provider, its whole life recorded, before the provider is switched on (B6) |

## 3. Per requirement

| Requirement | Tests |
|---|---|
| **R1** items and results | a batch mixing `ChatItem` and `EmbeddingItem` is refused; an id breaking the pattern, a duplicate, a blank id, a streaming request: each refused before any call, naming the item; results in reverse order are all matched; a missing id becomes `Expired` (or `Cancelled` after cancel); an unknown id from the provider fails loudly and is not a result; a duplicate result for one id fails loudly |
| **R2** capability | the table: supported or not, limits, window and `readOn` per provider and model; unknown model is not supported; `openai_compatible` is not supported unless declared in the dialect |
| **R3** splitting | a list one over the item limit makes two parts; one over the byte limit makes two parts; a part breaking a documented limit is refused **before any part is sent** (the fake sees nothing); a provider refusal of part 2 cancels part 1 and throws, and the fake shows the cancel was sent |
| **R4** polling | the sleeper records the backoff sequence up to the maximum; `run` past the deadline cancels, returns finished items as they are and the rest `Cancelled`; a provider error during polling is retried within the client's retry policy and then surfaces |
| **R5** native or fallback | default `REFUSE` throws `BatchNotSupportedException` with provider and model in the message and nothing sent; `CONCURRENT` runs every item through `chat` with at most `concurrency` in flight (asserted by a gauge in the fake client), honours a `RateLimited` wait through the sleeper, and the handle says `CONCURRENT`; items naming two models of one provider become two native batches under one handle, and a refusal of the second cancels the first; items for two providers are refused; concurrency 0 or 65 is refused |
| **R6** resume | `token()` then `parse` round-trips; the token contains no key, base URL query, request text or canary (asserted on the string); a new `Batches` on a new client reads progress and results from a parsed handle; a concurrent-mode handle reports it cannot be resumed |
| **R7** decorators | the census test; for each unaware decorator, a batch through it falls back and the fake provider underneath sees **no** native submit; for each aware decorator, its own guarantee holds (R8, R9) |
| **R8** masking | canaries in every item never appear in the `MockWebServer` bodies; `Succeeded` responses are unmasked; with a `MaskingStore`, a simulated restart (new client, parsed handle) still unmasks, and the table is deleted after the results are read; **without** one, every resumed masked item is `Failed` with `MASKING_LOST`, no result holds a placeholder, and `maskingLost` fires; the table never appears in the token or a request body |
| **R9** budgets and prices | a batch that does not fit is refused whole and the fake provider sees nothing; a fitting batch reserves all items; each read item charges its usage and releases its share; `Expired` and `Cancelled` charge nothing; `Failed` charges as a failed call; with no `@batch` line the standard rate is used; the `@batch` line parses with and without cache rates, and a malformed one fails with the line number |
| **R10** security | every request the `MockWebServer` sees carries the key for its host and only that host; a results URL on another host is refused; a results file with an over-long line is refused without reading on; provider files are deleted after results, kept with `keepProviderFiles()`, and a failed delete is reported and does not throw; no log line at INFO or above holds request text (captured log handler) |
| **R11** first users | a judge run with a `Batches` submits one batch and the report shows the mode; `ClassifierComparison` likewise; `weave eval --batch --mock` runs node cases through the fallback and prints the mode line; workflow cases are not batched; the pre-run estimate uses the `@batch` rate only for native providers |
| **R7** (named wrappers) | `JudgeMeter`: a judge batch adds every read item's usage to the judge cost, the same total as the same calls made one by one; `ServedModelRecorder`: the served model is reported per `Succeeded` item; `LlmCallCounter`: a batch that would exceed the optimizer's call budget is refused before any submit; `RoutingLLMClient`: a batch through it falls back, and the fake provider sees no native submit |
| **R12** telemetry | the listener sees submitted, progress, ended (with counts and cost), fallback and file-delete-failed events in order; no event holds a canary |
| **R13** no double payment | the intent record's tag is sent on the batch in the provider's label field; crash before the intent write: the next run submits once; crash between submit and token write, **provider that can find by tag**: found → resumed with zero new submits, confirmed absent → submitted once, lookup fails → refused; crash between submit and token write, **provider that cannot**: the next run submits **nothing**, exits non-zero and names `--batch-restart` (in a workflow: the step fails `BATCH_STATE_UNKNOWN`, and `journal.restartBatch(stepId)` then cancels and submits once); crash after the token write: the next run resumes and the fake provider sees zero new submits; `--batch-restart` cancels the recorded batch, then submits once; a record for another dataset version or script hash is reported and left alone; the record is deleted after the evaluation is recorded; the record holds no request text, key or canary; a write is atomic (a crash mid-write leaves the old record or none, never a broken one) |
| **R14** call telemetry | the old `ModelCallEvent` constructor gives `batch == null`; a batched item's event carries the mode and provider id; latency statistics leave batched events out and count them separately; the event's cost is the batch-rate charge |
| **R15** trace, inspect, Fabric | the trace event and the OTel record carry `llm4j.batch.mode` and `llm4j.batch.id`; a batched call does not move the latency percentiles or raise a latency-spike incident; `PriceBook` delegates to the core's parser: a table of lines (plain, search, cache, `@batch` with and without cache rates, malformed) gives the same result in both, a malformed line is refused with its line number, and cached tokens and native calls are priced at their rates; with no batch line the page says the standard rate was used; Fabric's Configuration page accepts and rejects batch lines as designed; the batch simulator scenario renders; `CostEstimator` uses the batch rate only for `weave eval --batch` |
| **R16** Spring | no `Batches` bean by default; with `enabled=true`, one per configured client, `fallback` defaults to `refuse`; a canary in a batch item never reaches the `MockWebServer` when the starter's masking is on; a budget set through `llm4j.budget` refuses an oversized batch |
| **R17** routing | covered under R7 |
| **R18** audit | with an `AuditLogger`, submit, cancel and end each write one event with handle, count, mode and counts, and no canary; without one, nothing is written; the Spring starter passes its logger |
| **R19** editor and doctor | `evalPlan(script, 'batch')` types `weave eval <script> --batch`; `weave doctor` prints native, fallback or not possible per provider and whether a batch price exists; the command reference lists both new flags (`make docs-check`) |
| **R21** embeddings | `OpenAiEmbeddingProvider`: `embed`, `embedBatch` and the batch request bodies pinned by `MockWebServer`, key per host, dimension checked; an embedding batch returns one `Embedded` per item with a copied vector (changing the returned array does not change a second read); a wrong-dimension vector is `Failed`; the Gemini embedding batch only after O8; DJL and ONNX fall back through `embedBatch` in bounded chunks; `embedBatch`'s meaning is unchanged (existing tests stay green) |
| **R22** `batch for each` | parse: the form with `max`, `timeout` and `fallback concurrent`; load errors, each naming the line: no `max`, an agent or `delegate` or tool or `human_prompt` in the body, two steps, a non-map target; `weave check`: an error for a provider that cannot batch without `fallback concurrent`, none with it, none for a native provider; run: one submit for N items, results stored under their keys, failed and expired items reach their own `on_failure` with `_error`; `timeout` cancels and routes the rest; item `retry` resubmits only failed items as one smaller batch, at most `retry` times; the run budget refuses an oversized loop before submitting; `pii: mask` keeps the table in the journal and a resumed run unmasks; kill points (before intent, between submit and token, after token, after results) never submit twice; a finished step replays without a provider; `cancel` and `supervise` (phase 33) reach the batch; trace events carry counts and no text; `weave graph` labels the loop; `weave test` and `--mock` work without a provider; the CTK scenario passes; `RepositoryScriptsTest` and `ToolKindCharacterizationTest` cover any new script |
| **R20** report | the report shows the mode per provider, native and fallback counts, and charged against standard cost; a run with no batch shows none of it |

## 4. Guards broken on purpose

Each of these is checked once by breaking the guard and watching a named test fail (CLAUDE.md principle 4), and the result is recorded in VERIFICATION §4:

- make `MaskingLLMClient.batchProvider()` pass the delegate's through unmasked → the canary test fails;
- make a decorator's default delegate instead of returning empty → the census and the R7 tests fail;
- let the budget submit a batch that does not fit → the all-or-nothing test fails;
- let a missing result id be dropped → the one-result-per-item test fails;
- follow a results URL on another host → the R10 test fails;
- make `JudgeMeter` hide batches again → the judge-batch test fails (a judge run silently falls back);
- let `weave eval --batch` submit when it finds an intent record with no token → the R13 double-payment test fails;
- count batched events in latency statistics → the R14 and R15 latency tests fail;
- return placeholders instead of `MASKING_LOST` when the table is gone → the R8 restart test fails;
- let `batch for each` accept a body with a `delegate`, or omit `max` → the R22 load-error tests fail;
- skip the tag lookup and resubmit after an unclear crash → the R13 tag tests fail.

## 5. Mutation testing

The decision classes (choosing native or fallback, splitting, matching results to ids, the budget reservation and release, and the choice between submit, resume and refuse in R13, for `weave eval` and `batch for each`) are added to a new PIT profile `mutation-batch` in `ai-agent4j` at the 85% threshold the credential profile uses, since a surviving mutant there means money or data handled wrongly.

## 6. Order of the builds

`loom-inspect*` and `loom-fabric` compile against the installed Loom jar, and Loom against the installed core. So the R15 tests run after `mvn -pl src/ai-agent4j,src/loom/ai-agent4j-loom -DskipTests install` (or `make observe-jars`), and a change to `ModelCallEvent` is installed before the inspect tests are trusted.

## 7. What is deliberately not tested in the default build

- Real provider batches: only the `@Tag("live")` fixtures, run by hand with the owner's estimate.
- A batch that really takes 24 hours: the fake clock covers the timing; a real long wait proves nothing more.
- Provider-side retention (29 days and so on): documented, not testable from here.
