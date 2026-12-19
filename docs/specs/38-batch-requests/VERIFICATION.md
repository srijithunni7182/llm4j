# Phase 38 verification plan: batch requests

Status: **draft for review** (2026-12-19); nothing built. Proposed sub-phases:

- **38a** the core types, `Batches`, the fallback, polling and resume, with `FakeBatchProvider` (R1 to R6, R12);
- **38b** decorators, masking, budgets and batch prices (R7 to R9);
- **38c** Anthropic (R2, R10);
- **38d** OpenAI, chat and Responses, through files (R2, R3, R10);
- **38e** Google Gemini (inline, then file);
- **38f** xAI (after O1), and the dialect switch for `openai_compatible` (B7);
- **38g** eval4j and `weave eval --batch` (R11);
- **38h** documentation and the skills.

Strategy: [TEST_STRATEGY.md](TEST_STRATEGY.md).

## 0. Before writing

| # | Check | Result |
|---|---|---|
| P1 | Read each vendor's official batch documentation: wire format, limits, window, discount, expiry, billing of failed and expired items, file retention, supported models; record the date | ◐ 2026-12-19: OpenAI (endpoints, 50%, 24 h), Anthropic (limits, 50%, 24 h, 29 days) and Gemini (50%, inline and file sizes) from the vendors' pages; xAI, Groq, Together and Kimi from search summaries and secondary sources only (DESIGN §3, marked ▲ and ?) |
| P2 | Settle O1 (xAI) from xAI's own pages and a fixture | open |
| P3 | Owner's decisions on B1 to B12, especially B2 (fallback opt-in), B3 (budget all or nothing), B8 (price format) and B12 (masking after a restart) | open |
| P4 | Settle O5 and O6 (caching and expired billing) per provider from fixtures | open |
| P5 | Estimate for the live fixtures (one batch of a few small requests per provider, one item made to fail) and ask before running | open; will be put to the owner first |

## 1. Acceptance criteria

| # | Criterion | Evidence |
|---|---|---|
| A1 | Every submitted item gets exactly one result, in any order, with gaps, duplicates and unknown ids handled as designed | the R1 tests |
| A2 | `batchCapability(model)` answers per provider and model, unknown means not supported, every supported row has a `readOn` date | the capability table test |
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

## 3. Manual checks

| # | Check |
|---|---|
| M1 | A real `weave eval --batch` on one native provider gives the same pass and fail as without `--batch`, at the batch price shown in the estimate (the owner's estimate first) |
| M2 | Kill the JVM after submit, start again, resume from the token, read the results |
| M3 | Reading the provider table in the wiki, a developer can tell whether their provider and model batch natively, the discount, the wait, and how long the provider keeps the data |

## 4. Guards broken on purpose

Record here which test failed when each guard in TEST_STRATEGY §4 was broken. Not yet done.

## 5. Documentation to update with the code (CLAUDE.md principle 7)

`src/ai-agent4j/wiki` (a new page on batch requests, linked from `Home.md`; the providers page; the budgets page for `@batch` prices), the eval4j README and wiki, `LOOM_GUIDE.md` and `docs/guide` where `weave eval` is described, the generated command reference (`make regen` after the `--batch` flag), `docs/API_COMPATIBILITY.md` (the new package, `LLMClient.batchProvider()`, the `prices.properties` line), `docs/RELEASE_NOTES_<version>.md`, `llms.txt`, the `llm4j-eval-design` and `llm4j-workflow-guide` skills where they talk about eval cost, `docs/security/secure-by-construction.md` (batch data retention, files at the provider), and the specs README rows.

## 6. Results

Not started.
