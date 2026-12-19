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
| **Capability table test** | `batchCapability(model)` for a table of providers and model names, including unknown ones; `readOn` present for every supported row (R2) |
| **Decorator census test** | finds every `LLMClient` implementation in the repository's main sources (a fixed list checked against the classpath, as `WeightRuleTest` checks modules) and asserts each either returns empty from `batchProvider()` or is on the reviewed list of batch-aware decorators (R7) |
| **Hand-written fake budget and price table** | reserve-all-or-nothing, per-item charge and release (R9) |
| **Canary PII text** (`privacy.Canary`) | that no canary leaves the process unmasked in any request body the `MockWebServer` sees (R8) |
| **Recorded fixtures** (`@Tag("live")`, run by hand with the owner's estimate first) | one small real batch per provider, its whole life recorded, before the provider is switched on (B6) |

## 3. Per requirement

| Requirement | Tests |
|---|---|
| **R1** items and results | an id breaking the pattern, a duplicate, a blank id, a streaming request: each refused before any call, naming the item; results in reverse order are all matched; a missing id becomes `Expired` (or `Cancelled` after cancel); an unknown id from the provider fails loudly and is not a result; a duplicate result for one id fails loudly |
| **R2** capability | the table: supported or not, limits, window and `readOn` per provider and model; unknown model is not supported; `openai_compatible` is not supported unless declared in the dialect |
| **R3** splitting | a list one over the item limit makes two parts; one over the byte limit makes two parts; a refusal of part 2 cancels part 1 and throws, and the fake shows the cancel was sent |
| **R4** polling | the sleeper records the backoff sequence up to the maximum; `run` past the deadline cancels, returns finished items as they are and the rest `Cancelled`; a provider error during polling is retried within the client's retry policy and then surfaces |
| **R5** native or fallback | default `REFUSE` throws `BatchNotSupportedException` with provider and model in the message and nothing sent; `CONCURRENT` runs every item through `chat` with at most `concurrency` in flight (asserted by a gauge in the fake client), honours a `RateLimited` wait through the sleeper, and the handle says `CONCURRENT`; items with two models are refused natively; concurrency 0 or 65 is refused |
| **R6** resume | `token()` then `parse` round-trips; the token contains no key, base URL query, request text or canary (asserted on the string); a new `Batches` on a new client reads progress and results from a parsed handle; a concurrent-mode handle reports it cannot be resumed |
| **R7** decorators | the census test; for each unaware decorator, a batch through it falls back and the fake provider underneath sees **no** native submit; for each aware decorator, its own guarantee holds (R8, R9) |
| **R8** masking | canaries in every item never appear in the `MockWebServer` bodies; `Succeeded` responses are unmasked; after a simulated restart (new client, parsed handle) the results stay masked and `maskingLost` fires |
| **R9** budgets and prices | a batch that does not fit is refused whole and the fake provider sees nothing; a fitting batch reserves all items; each read item charges its usage and releases its share; `Expired` and `Cancelled` charge nothing; `Failed` charges as a failed call; with no `@batch` line the standard rate is used; the `@batch` line parses with and without cache rates, and a malformed one fails with the line number |
| **R10** security | every request the `MockWebServer` sees carries the key for its host and only that host; a results URL on another host is refused; a results file with an over-long line is refused without reading on; provider files are deleted after results, kept with `keepProviderFiles()`, and a failed delete is reported and does not throw; no log line at INFO or above holds request text (captured log handler) |
| **R11** first users | a judge run with a `Batches` submits one batch and the report shows the mode; `ClassifierComparison` likewise; `weave eval --batch --mock` runs node cases through the fallback and prints the mode line; workflow cases are not batched; the pre-run estimate uses the `@batch` rate only for native providers |
| **R12** telemetry | the listener sees submitted, progress, ended (with counts and cost), fallback and file-delete-failed events in order; no event holds a canary |

## 4. Guards broken on purpose

Each of these is checked once by breaking the guard and watching a named test fail (CLAUDE.md principle 4), and the result is recorded in VERIFICATION §4:

- make `MaskingLLMClient.batchProvider()` pass the delegate's through unmasked → the canary test fails;
- make a decorator's default delegate instead of returning empty → the census and the R7 tests fail;
- let the budget submit a batch that does not fit → the all-or-nothing test fails;
- let a missing result id be dropped → the one-result-per-item test fails;
- follow a results URL on another host → the R10 test fails.

## 5. Mutation testing

The decision classes (choosing native or fallback, splitting, matching results to ids, the budget reservation and release) are added to a new PIT profile `mutation-batch` in `ai-agent4j` at the 85% threshold the credential profile uses, since a surviving mutant there means money or data handled wrongly.

## 6. What is deliberately not tested in the default build

- Real provider batches: only the `@Tag("live")` fixtures, run by hand with the owner's estimate.
- A batch that really takes 24 hours: the fake clock covers the timing; a real long wait proves nothing more.
- Provider-side retention (29 days and so on): documented, not testable from here.
