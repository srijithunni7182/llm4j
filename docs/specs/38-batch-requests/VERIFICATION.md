# Phase 38 verification plan: batch requests

Status: **spec final** (2026-12-19: amended after a review against every module of the stack; all decisions B1 to B16 taken by the owner the same day). **38a and 38b built** (2026-12-19); 38c to 38k not started. Sub-phases:

- **38a** the core types (chat and embedding items), `Batches`, the fallback, polling and resume, with `FakeBatchProvider` (R1 to R6, R12);
- **38b** wrappers, masking, budgets and batch prices, in core and the named Loom and eval4j wrappers (R7 to R9, R17);
- **38c** the OpenAI-style batch format: OpenAI chat and Responses through files, the new `OpenAiEmbeddingProvider` and its embedding batch, the dialect switch for `openai_compatible` (R2, R3, R10, R21, B7);
- **38d** Gemini (chat, and embeddings after O8) and Anthropic, as equals, in either order (R2, R10, R21);
- **38e** xAI, after O1;
- **38f** call telemetry and audit in core (R14, R18);
- **38g** eval4j, eval4j-report and `weave eval --batch` with its journal and tag lookup (R11, R13, R20);
- **38h** `batch for each` in Loom: grammar, `weave check`, the executor, the journal, the trace, `weave graph`, the CTK scenario, the VS Code grammar and snippets (R22, R13);
- **38i** the trace, `CostEstimator`, loom-inspect and Fabric, with `PriceBook` on the core's parser (R15), after 38f to 38h are installed;
- **38j** the Spring starter, the editor's eval plan and `weave doctor` (R16, R19);
- **38k** documentation and the skills.

Strategy: [TEST_STRATEGY.md](TEST_STRATEGY.md).

## 0. Before writing

| # | Check | Result |
|---|---|---|
| P1 | Read each vendor's official batch documentation: wire format, limits, window, discount, expiry, billing of failed and expired items, file retention, supported models; record the date | ◐ 2026-12-19: OpenAI (endpoints, 50%, 24 h), Anthropic (limits, 50%, 24 h, 29 days) and Gemini (50%, inline and file sizes) from the vendors' pages; xAI, Groq, Together and Kimi from search summaries and secondary sources only (DESIGN §3, marked ▲ and ?) |
| P2 | Settle O1 (xAI) from xAI's own pages and a fixture | **done 2026-12-19** for the API's shape: a recorded batch of three (38e); the discount rate is not confirmed from xAI's own pages |
| P3 | Owner's decisions on B1 to B16 | **done 2026-12-19**: all taken; B5, B10, B11, B12 and B13 changed from the draft (DESIGN §7) |
| P6 | O7 per provider: the field that carries the tag, and listing recent batches by it, recorded in each provider's live fixture | ◐ xAI: the batch name, found by listing (checked live, 38g); OpenAI metadata and Gemini `display_name` carry it but are not asked; Anthropic has no field. No live fixture for those three (no working key) |
| P7 | Settle O8: whether Gemini's batch mode takes embedding requests, and their shape | open |
| P8 | Check the keys before any live fixture: a memory note from 2026-11-27 and 28 says only the xAI key worked in this cloud environment (OpenAI and Anthropic 401, Perplexity 403); re-probe cheaply (`/v1/models`) first | **done 2026-12-19**: re-probed; only the xAI key works, so only xAI is switched on |
| P4 | Settle O5 and O6 (caching and expired billing) per provider from fixtures | open |
| P5 | Estimate for the live fixtures (one batch of a few small requests per provider, one item made to fail) and ask before running | **done**: the owner set a limit of $2 (at most $3); spent under $0.01, on xAI only |

## 1. Acceptance criteria

| # | Criterion | Evidence |
|---|---|---|
| A1 | Every submitted item gets exactly one result, in any order, with gaps, duplicates and unknown ids handled as designed | the R1 tests |
| A2 | `capability(kind, model)` answers per provider and model, unknown means not supported, every supported row has a `readOn` date | the capability table test |
| A3 | Large lists split to the provider's limits, and a refused part cancels the accepted ones | the R3 tests |
| A4 | `run` never blocks past its deadline and never sleeps for real in tests | the R4 tests |
| A5 | The default refuses an unsupported batch; the opt-in fallback is bounded, rate-limit aware and reported | the R5 tests |
| A6 | A native batch is resumed from its token in a new process; the token holds no secret or request text | the R6 tests |
| A7 | Every decorator in the repository either hides batches or keeps its guarantee for them | the census test and R7 |
| A8 | No PII canary leaves the process in a masked batch; budgets reserve all or nothing and charge per item | the R8 and R9 tests |
| A9 | Keys are per host on every call; foreign results URLs are refused; results are streamed with bounds; provider files are deleted by default | the R10 tests |
| A10 | `weave eval --batch` and eval4j use batches and show the mode and the rate used | the R11 tests |
| A11 | A recorded real batch exists for each switched-on provider, and the documentation date is in its data | the fixtures; the capability data |
| A12 | The `mutation-batch` profile passes its threshold | PIT report |
| A13 | The docs say which providers batch natively, which fall back, the discount, the window and the data retention | §3 |
| A14 | `JudgeMeter`, `ServedModelRecorder` and `LlmCallCounter` keep their guarantee for batches, and `RoutingLLMClient` hides them | the R7 wrapper tests |
| A15 | No crash point makes `weave eval --batch` submit the same batch twice | the R13 tests |
| A16 | A batched call carries its mode in call telemetry, the trace and OTel, and never counts as latency | the R14 and R15 tests |
| A17 | Fabric and inspect price a native call at its batch rate, or say the standard rate was used | the R15 tests |
| A18 | The Spring starter makes no `Batches` bean unless asked, and the one it makes keeps masking and budgets | the R16 tests |
| A19 | Batch submit, cancel and end are audited when a logger is given | the R18 tests |
| A20 | The editor, `weave doctor`, the command reference and the eval report show batch mode as designed | the R19 and R20 tests |
| A21 | Every module of the stack is either changed as designed or listed as not affected with a reason (DESIGN §6c) | review of the pull request against §6c |
| A22 | A resumed masked batch never returns placeholders as data: it unmasks from its store or fails `MASKING_LOST` | moot (38b): masking is one way and keeps no table; DESIGN R8 |
| A23 | Embedding batches return one copied vector per item; `OpenAiEmbeddingProvider` works for calls and batches; local providers fall back | the R21 tests |
| A24 | `batch for each` accepts only one stateless step with `max`, is checked offline, never submits twice across kill points, replays, and reaches `cancel` and `supervise` | the R22 tests and the CTK scenario |
| A25 | After an unclear crash, a provider that can find by tag resumes or submits once; one that cannot refuses, with a way to restart in the CLI and in the journal | the R13 tag tests |

## 2. Traceability

| Requirement | Tests (TEST_STRATEGY §3) | Criterion |
|---|---|---|
| R1 | items and results | A1 |
| R2 | capability table | A2, A11 |
| R3 | splitting | A3 |
| R4 | polling | A4 |
| R5 | native or fallback | A5 |
| R6 | resume | A6 |
| R7 | decorator census, per-decorator tests | A7 |
| R8 | masking with canaries | A8 |
| R9 | budget and price tests | A8 |
| R10 | security tests | A9 |
| R11 | eval4j and `weave eval` tests | A10 |
| R12 | listener tests | A1, A5 |
| R13 | crash-point tests | A15 |
| R14 | call telemetry tests | A16 |
| R15 | trace, inspect and Fabric tests | A16, A17 |
| R16 | Spring context tests | A18 |
| R17 | routing test (under R7) | A14 |
| R18 | audit tests | A19 |
| R19 | extension, doctor and reference tests | A20 |
| R20 | report tests | A20 |
| R21 | embedding tests | A23 |
| R22 | `batch for each` tests, CTK scenario | A24, A15 |

## 3. Manual checks

| # | Check |
|---|---|
| M1 | A real `weave eval --batch` on one native provider gives the same pass and fail as without `--batch`, at the batch price shown in the estimate (the owner's estimate first) |
| M2 | Kill the JVM after submit, start again, resume from the token, read the results |
| M3 | Reading the provider table in the wiki, a developer can tell whether their provider and model batch natively, the discount, the wait, and how long the provider keeps the data |
| M4 | On a running Fabric, a `weave eval --batch` run shows its spend at the batch rate and no latency incident |
| M5 | In VS Code, the batch mode of the eval plan types the right command and the run completes |
| M6 | A real `batch for each` over a few documents on one native provider: kill the process after submit, run again, see it resume and finish at the batch price |

## 4. Guards broken on purpose

Record here which test failed when each guard in TEST_STRATEGY §4 was broken.

| Guard | Broken how | Test that failed |
|---|---|---|
| `DefaultLLMClient`'s batch check refuses a grounded item (38a) | the condition made always false | `DefaultClientBatchTest.refusesAGroundedRequestBecauseGroundingIsNotBatched` |
| `DefaultLLMClient`'s batch check refuses tools the provider cannot call (38a) | the `requireToolSupport` call removed | `DefaultClientBatchTest.refusesToolsTheProviderCannotCallBeforeAnythingIsSent` |
| Masking applies to batches (38b) | `MaskedBatchProvider.submit` sends the original items | `MaskedBatchTest.noPersonalDataInAnyItemReachesTheProvider` |
| A wrapper that does not know batches hides them (38b) | `RoutingLLMClient.batchProvider()` passes its first client's batch API through | `BatchWrapperCensusTest.everyClientImplementationIsReviewedForBatches` and `aBatchThroughARouterRunsAsRoutedCallsAndNeverReachesTheBatchApi` |
| The budget reserves all or nothing (38b) | `reserveAll` swallows a refusal and sends the item unreserved | `BudgetedBatchTest.aBatchThatDoesNotFitIsRefusedWholeAndNothingIsSent` and `aCostBudgetWithNoPriceForTheModelRefusesTheBatch` |
| A batched call is never latency (38i) | `RunState.modelEnded` lets a batched call reach the duration detectors | `TelemetryIncidentsTest.aBatchedCallsQueueWaitIsNeverASpikeAndNeverInTheLatency` |
| The Spring bean refuses by default (38j) | `refuse` mapped to the concurrent fallback | `BatchesTest.aClientThatCannotBatchIsRefusedByDefaultAndNothingIsSent` |
| The starter adds nothing unasked (38j) | not broken by hand: the first version registered `Llm4jBatchProperties` in every context | `ZeroMagicTest.anEmptyContextHasOnlyTheInertBeans` |

## 5. Documentation to update with the code (CLAUDE.md principle 7)

`src/ai-agent4j/wiki` (a new page on batch requests, linked from `Home.md`; the providers page; the budgets page for `@batch` prices), the eval4j README and wiki, `LOOM_GUIDE.md` and `docs/guide` where `weave eval` is described, the generated command reference (`make regen` after the `--batch` flag), `docs/API_COMPATIBILITY.md` (the new package, `LLMClient.batchProvider()`, the `prices.properties` line), `docs/RELEASE_NOTES_<version>.md`, `llms.txt`, the `llm4j-eval-design` and `llm4j-workflow-guide` skills where they talk about eval cost, `docs/security/secure-by-construction.md` (batch data retention, files at the provider), the observability pages in `wiki/` and the Fabric docs (batched calls, the batch price column, latency), the Spring starter's README and configuration metadata (`llm4j.batch`), `src/loom/vscode-loom/REFERENCE.md` and `CHANGELOG.md`, the eval4j-report README, the `llm4j-loom-deployer` skill (reading batch spend on Fabric), and the specs README rows. For `batch for each` (R22): `LOOM_GUIDE.md`, `LOOM_PROMPT.md`, `docs/guide/06-build-the-workflow.md`, the `llm4j-workflow-guide` and `llm4j-workflow-patterns` skills, the VS Code grammar and snippets. For embeddings (R21): the RAG and embeddings wiki pages and the `embedBatch` javadoc.

## 6. Results

### 38a: the core types, `Batches`, the fallback, polling and resume (2026-12-19)

Built in `io.github.llm4j.batch` (core), with `batchProvider()` defaults on `LLMClient`, `LLMProvider` and `EmbeddingProvider`, and `DefaultLLMClient` exposing its provider's batch API behind the per-call checks. Requirements R1 to R6 and R12, and R21's core half (embedding items, the embedding fallback); no provider has a batch API yet (38c to 38e).

Refinements to the sketch, now in DESIGN §5: one `BatchProvider` for chat and embeddings (no separate `EmbeddingBatchProvider`), working one part at a time with `check` and `sizeOf` hooks so every item is checked before any part is sent; `BatchResult`'s alternatives are nested records; `Batches.await(handle)`; `BatchHandle` carries the kind and the item ids, and its token leaves the ids out, so `withItemIds` gives them back before results are read; `readOn` is a `LocalDate`. `MaskingStore`, `auditLogger` and `keepProviderFiles` belong to 38b, 38f and 38c.

| Criterion | Evidence | Result |
|---|---|---|
| A1 | `BatchesNativeTest` (order, gaps, duplicates, unknown ids) | met |
| A3 | `BatchesNativeTest` (split by count, by bytes, by model; exact limits; a refused part cancels the accepted ones) | met |
| A4 | `BatchesPollingTest` (backoff, deadline, give-up after the grace period, interrupt); no test sleeps for real | met |
| A5 | `BatchesFallbackTest`, `BatchesEdgeCasesTest` (refusal by default, bounded concurrency, rate limits, listener) | met |
| A6 | `BatchHandleTest` (token round trip in a new `Batches`, no canary, no item id) | met |
| A12 | `mutation-batch` (the package and `DefaultLLMClient$CheckedBatchProvider`, threshold 85): **98 %** (246 killed, 3 timed out, 5 survived). The survivors: two conditional boundaries that cannot change a result (the largest window, the cap on the poll interval), restoring the interrupt flag on a pool thread after a rate-limit wait, `setDaemon` (the test JVM's threads are daemons already, so the pool's inherit it), and one arithmetic change in `Embedded.hashCode` | met |
| A23 (core half) | `BatchesEmbeddingTest` (chunks, dimension and count checks, native path) | met for the fallback; `OpenAiEmbeddingProvider` is 38c |

Coverage of `io.github.llm4j.batch`: 100 % of lines and branches; the JaCoCo rule asks for 0.95 and 0.90. Docs: the new wiki page `Batch-Requests.md` (its nine samples compiled and run by `BatchDocsExamplesTest`), `Home.md`, the module README and `llms.txt`, the root `llms.txt`, `API_COMPATIBILITY.md` and the 6.3.0 release notes.

### 38b: wrappers, masking, budgets and batch prices (2026-12-19)

Built in core: `BatchProvider.prepare` (called once with every item before the first part is sent; its `abandon()` when a part is refused), `ForwardingBatchProvider` for wrapper authors, `MaskingLLMClient` and `BudgetedLLMClient` batch-aware, `PriceTable.batchPrice` (`model@batch` lines) and `BudgetSet.charge` (spend that was never held back: a batch read after a restart). `DefaultLLMClient`'s checked provider now extends `ForwardingBatchProvider`. Outside core: eval4j's `LlmCallCounter` and Loom's `JudgeMeter` and `ServedModelRecorder` are batch-aware; `RoutingLLMClient` and the test doubles hide batches. Requirements R7 to R9 and R17.

**A deviation from the owner's decision B12, to confirm.** B12 assumed `MaskingLLMClient` keeps a placeholder table and unmasks answers. It does neither: it masks one way, with generic labels such as `[EMAIL]`, for calls as for batches. So there is no table to keep across a restart, and `MaskingStore`, `MASKING_LOST` and `maskingLost` are not built. A batch is masked exactly as a call is, and its answers pass through as a call's do (DESIGN R8, amended).

Refinements: the budget reserves in `prepare`, so `Batches` refuses a batch that does not fit before any part is sent, and a part sent without a preparation is reserved on its own, all or nothing. Each held item is sent with its `maxTokens` capped to what the budget can still afford, as a call is, so the wiki tells users to set `maxTokens` on budgeted batch items. Results are read once per part for charging: reading them twice charges once, and the judge meter counts once.

| Criterion | Evidence | Result |
|---|---|---|
| A7 | `BatchWrapperCensusTest` (every `LLMClient` in the repository's main code is batch-aware or hides batches) | met |
| A8 | `MaskedBatchTest` (no PII reaches the provider; a fake provider, the `MockWebServer` canary test comes with the first real provider in 38c), `BudgetedBatchTest`, `BatchWrapperEdgesTest`, `BatchPrepareTest` (all or nothing, charged per item), `BatchPriceTest`, `UnreservedChargeTest` (the `@batch` price, the ordinary-price fallback, a read after a restart) | met |
| A14 | `LlmCallCounterBatchTest`, `JudgeMeterBatchTest`, `ServedModelRecorderBatchTest`; the router in `BatchWrapperCensusTest.aBatchThroughARouterRunsAsRoutedCallsAndNeverReachesTheBatchApi` | met |
| A22 | moot: masking keeps no table | not applicable |
| A12 | `mutation-batch`, now also over `MaskingLLMClient$MaskedBatchProvider`, `BudgetedLLMClient$BudgetedBatchProvider` and `PriceTable`: **97.5 %** (341 killed, 3 timed out, 9 survived). No survivor is in the two wrappers. The survivors: the five from 38a, `ConcurrentRun`'s `shutdown` in its constructor (its pool also stops when closed), `ItemIds.require` returning an empty string (no caller uses what it returns), and two boundaries on `eq < 0` in `PriceTable.load`, code from before this phase that a line starting with `=` reaches only as an empty model name | met |

Docs: `Batch-Requests.md` (status, a Wrappers section with batch prices, provider authors), `Budgets-and-Rate-Limits.md` (`@batch` lines), both `llms.txt`, `API_COMPATIBILITY.md`, the 6.3.0 release notes, and DESIGN R8, B12, O4, R12 and the API sketch, TEST_STRATEGY R8 and its guards.

### 38c to 38e: the providers' batch formats, and xAI switched on (2026-12-19)

Built: `OpenAiStyleBatches` (OpenAI's file format, used by chat completions, the Responses API and the new `OpenAiEmbeddingProvider` when a dialect declares it), `RequestListBatches` (a batch created empty and its requests added: xAI), `AnthropicBatches` and `GeminiBatches` (`withBatch` on each provider), and `BatchLimits`, which keeps the vendors' documented limits with the date they were read. The HTTP layer gained a streamed GET with bounded lines, DELETE and a byte upload. Requirements R2, R10, R21's provider half.

Following B6, every built-in vendor stays off until a real batch is recorded. Only the xAI key worked in this environment (§0 P8, re-probed), so **xAI is the only provider switched on**, for the Grok 4 family, after a batch of three requests recorded on 2026-12-19 (two answered, one refused) settled the status counters, the paged results with a per-item error, and finding a batch by the name it was created with. The fixtures are scrubbed of the key id. OpenAI, Anthropic and Gemini are tested against stand-in servers built from their documentation and stay off; xAI's discount rate is not confirmed from its own pages.

| Criterion | Evidence | Result |
|---|---|---|
| A2 | `BatchCapabilitiesTest`, `OpenAiStyleBatchesTest.noBuiltInDialectBatchesUntilARealBatchHasBeenRecorded` (xAI on, the others off) | met |
| A9 | `OpenAiStyleBatchesTest` (key per request, provider ids checked before a URL, files deleted, the upload deleted on refusal), `BoundedLinesTest`, `NativeBatchWireTest` (Anthropic's results address only on its own host, Gemini, the add-requests format) | met |
| A11 | `RecordedXaiBatchTest` (the recorded batch, dated); `LiveXaiBatchTest` (tagged live: creates, finds, reads and cancels a two-item batch) | met for xAI; OpenAI, Anthropic and Gemini have no recorded batch and stay off |
| A23 | `OpenAiStyleBatchesTest` (the embedding provider for calls and batches) | met |

### 38f: call telemetry and audit (2026-12-19)

| Criterion | Evidence | Result |
|---|---|---|
| A16 (call telemetry) | `BatchTelemetryTest` (one `ModelCallEvent` per chat item, marked batched, priced at the batch rate, kept out of latency by `StatsAccumulator`) | met |
| A19 | `BatchTelemetryTest` (`BATCH_SUBMITTED`, `BATCH_CANCELLED`, `BATCH_ENDED` with counts and ids, no text; a failing logger does not stop the batch) | met |

### 38g: never paying twice, and evaluations (2026-12-19)

Built: `BatchProvider.submit` carries a tag stored where the provider keeps a label (xAI's name, Gemini's `display_name`, OpenAI's metadata; Anthropic has none), `BatchProvider.find(tag)`, `Batches.submitOnce` with `BatchCheckpoint` and `Batches.restart`; eval4j's `JudgeBatch` and `ClassifierComparison.Builder.batched`; `weave eval --batch` and `--batch-restart`; the batch table in the eval4j report. Only xAI looks a batch up by its tag (checked live, §0 P6 for xAI); the others answer "unknown", so an unclear crash refuses rather than resend.

| Criterion | Evidence | Result |
|---|---|---|
| A10 | `JudgeBatchTest`, `LlmCallCounterBatchTest`, `BatchedModelsTest`, `BatchTableTest` | met; whole-workflow cases are not batched |
| A15, A25 | `SubmitOnceTest` (every crash point: before the intent, after it, after the submit, after the token; found, absent and unknown), `BatchedModelsTest` (a changed dataset is refused until `--batch-restart`) | met |
| M1, M2 | a real `weave eval --batch` and a killed JVM | not run: the eval would need a real dataset on xAI; the crash points are covered by the tests above |

### 38h: `batch for each` in Loom (2026-12-19)

| Criterion | Evidence | Result |
|---|---|---|
| A24 | `BatchForEachTest` (one step, `max` required, offline capability check, journaled under the step id, resumed after a crash, `batch_state_unknown` until `journal.restartBatch`, failures to `on_failure`, never paid again as a call), `BatchForEachCtkConformanceTest` and the `batch_for_each` CTK scenario | met, except that `cancel` and `supervise` do not yet reach a running batch |

### 38i: the trace, prices, inspect and Fabric (2026-12-19)

Refinement: inspect-core and Fabric keep their own price parser (B13: they stay free of the core); `PriceBookParityTest` reads the same lines with both and requires the same prices and problems. Spans carry no cache token counts, so inspect cannot price the prompt cache. Agents' calls are never batched; the trace fields are there for every model call all the same.

| Criterion | Evidence | Result |
|---|---|---|
| A16 (trace and OTel) | `BatchForEachTest.eachBatchedStepIsMarkedInTheTraceSoReadersKeepItOutOfLatency`, `ExtractMappingTest` (`llm4j.batch.mode` and `llm4j.batch.id`), `TelemetryIncidentsTest` (no latency spike from a batch) | met |
| A17 | `TelemetryIncidentsTest` (a native call at its batch line; the standard-rate note), `PriceBookParityTest`, `PriceTableParseTest`, `FabricServerTest` (search, cache and batch price entries), `ScenarioTest` (`batch-expired`) | met |
| — | `BatchCostTest`: `weave review`, `preflight` and `whatif` never use a batch price | met |
| M4 | a running Fabric | not run; the simulator's `batch-expired` scenario shows the row and the note |

### 38j: Spring, the editor and `weave doctor` (2026-12-19)

Refinement: one `Batches` bean over the primary `LLMClient` chain, not one per named client (named clients carry no budget or masking); the properties are a record of their own, `Llm4jBatchProperties`, so `Llm4jProperties`' constructor binding is unchanged. `weave doctor` reports the models of extract and intentclassify steps only, since nothing else can be batched, and warns only when a script that batches has a price file without the batch line.

| Criterion | Evidence | Result |
|---|---|---|
| A18 | `BatchesTest` in the starter (no bean unless enabled; refused by default with nothing sent; the concurrent fallback masked through the chain; the audit with no text; wrong settings; the user's own bean wins), `MetadataAndReadmeTest` | met |
| A20 | `tools.test.ts` (the batch plan and its confirmation), `snippets.test.ts`, `DoctorBatchTest` (native, fallback, not possible; the batch price line; the command), the command reference (regenerated), `BatchTableTest` | met |
| M5 | VS Code by hand | not run |

### 38k: documentation and skills (2026-12-19)

Updated: `Batch-Requests.md` (status; watching, Spring, the editor and doctor), the core module README (no longer "coming"), the root README, both `llms.txt`, `docs/security/secure-by-construction.md` (batches keep a call's guarantees; data retention), `Your-First-Run.md`, the `llm4j-loom-deployer` skill (the batch row and the `@batch` line), the `llm4j-eval-design` mapping (`weave eval --batch` for a scheduled run), the release notes, `API_COMPATIBILITY.md` and the specs README. A13 met (the wiki's provider table); A21 is for the review of the pull request.

### Across the phase

- **A12:** `mutation-batch`, now also over `OpenAiStyleBatches`, `RequestListBatches`, `AnthropicBatches` and `GeminiBatches`, with live, integration and fragile tests excluded so no mutant makes a paid call: **91.4 %** (606 killed, 3 timed out, 37 survived, 20 not covered, of 666; threshold 85). `Batches` and the wrappers are as in 38b. The provider formats score lower: `OpenAiStyleBatches` 89 %, `RequestListBatches` 87 %, `AnthropicBatches` 77 %, `GeminiBatches` 69 %. In each, one survivor removes the provider's second `check` of an item in `submit`, which `Batches` has already checked before any part is sent, so no `Batches` user can see the difference. The rest are progress counters, `sizeOf` arithmetic, HTTP status and error-category mappings, and paths only a live provider reaches (`find` on a page past the first). Those classes need more stand-in server tests before OpenAI, Anthropic or Gemini is switched on.
- **Live spend:** under $0.01 of the owner's $2 limit, all on xAI (the recorded batch, a two-item live batch, and the tag lookup).
- **Not built:** a batch-rate estimate for `weave eval --batch` (the estimate uses the standard rate, too high, never too low); resubmitting a retried batched item as a batch; `cancel` and `supervise` reaching a running `batch for each`; `keepProviderFiles` and the `fileDeleteFailed` listener event; batching whole-workflow eval cases. A classifier is batched only with `samples: 1`. PII traces of a masked batch may be written twice. The offline client factories are not refused by the capability check.
- **Defects found by the end-of-session checks, fixed in 38k:** `OpenAiStyleBatchesTest` still expected xAI off after 38e switched it on, so the core module's fast tier had been red since 38e (only `test-core` and `docs-check` had run between); and 38j's `Llm4jBatchProperties` was registered in every context, which the starter's `ZeroMagicTest` caught. It is now registered only with `llm4j.batch.enabled=true`.
- **Tiers at the end:** `make test-fast` on ai-agent4j, eval4j, eval4j-report, Loom, loom-inspect-core, loom-inspect, loom-fabric and the Spring starter, with the coverage gates: green. `ServerLinkTest.finishDeliversWhatIsLeftQuickly_andDoesNotWaitForADownServer` in loom-inspect failed once and passed on three reruns; it is a timing test in code this phase did not touch. `make format-check`, `make docs-check`, `make test-core` and `make test-oracle`: green. The other `slow` tests and the full tier are left to CI.

### Review fixes after PR 165 (2026-12-20)

Nine findings from the owner's review, all checked against the code; all real.

| Finding | Fix | Evidence |
|---|---|---|
| A retried create billed twice | creates are sent once; a lost reply keeps the intent | `NativeBatchWireTest`, `OpenAiStyleBatchesTest`, `BatchReviewFixesTest` |
| Work key ignored schema and tools | key hashes the whole request | `BatchLoopFingerprintTest` (fails with the fix removed) |
| A clean refusal left an intent that blocked a retry | cleared unless the outcome is unknown | `BatchReviewFixesTest` |
| An empty xAI batch resumed forever | `find` skips a tagged batch with no requests | `NativeBatchWireTest` |
| Budget reservation leaked on cancel | `cancel` releases it | `BudgetedBatchTest` |
| Deadline cancel threw on ended parts | skip ended parts, isolate failures | `BatchReviewFixesTest` |
| Swallowed charge listener error | logged | code |
| Fallback waited past the deadline | cancel flag and bounded grace | `ConcurrentRunTest`, `BatchesFallbackTest` |
| A resumed handle lost cancel state and window | cancelled state is read from progress; **the window is still not carried in the token** (all providers use 24 h today) | `BatchReviewFixesTest` |

Still open: a reservation is released only if the caller cancels; an `await` that throws, or results never read, keep it until the budget resets.
