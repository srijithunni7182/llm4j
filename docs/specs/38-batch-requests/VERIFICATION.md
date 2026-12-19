# Phase 38 verification plan: batch requests

Status: **draft for review** (2026-12-19, amended the same day after a review against every module of the stack); nothing built. Proposed sub-phases:

- **38a** the core types, `Batches`, the fallback, polling and resume, with `FakeBatchProvider` (R1 to R6, R12);
- **38b** wrappers, masking, budgets and batch prices, in core and the named Loom and eval4j wrappers (R7 to R9, R17);
- **38c** Anthropic (R2, R10);
- **38d** OpenAI, chat and Responses, through files (R2, R3, R10);
- **38e** Google Gemini (inline, then file);
- **38f** xAI (after O1), and the dialect switch for `openai_compatible` (B7);
- **38g** call telemetry and audit in core (R14, R18);
- **38h** eval4j, eval4j-report and `weave eval --batch` with its journal (R11, R13, R20);
- **38i** the trace, `CostEstimator`, loom-inspect and Fabric (R15), after 38g and 38h are installed;
- **38j** the Spring starter, the VS Code extension and `weave doctor` (R16, R19);
- **38k** documentation and the skills.

Strategy: [TEST_STRATEGY.md](TEST_STRATEGY.md).

## 0. Before writing

| # | Check | Result |
|---|---|---|
| P1 | Read each vendor's official batch documentation: wire format, limits, window, discount, expiry, billing of failed and expired items, file retention, supported models; record the date | ◐ 2026-12-19: OpenAI (endpoints, 50%, 24 h), Anthropic (limits, 50%, 24 h, 29 days) and Gemini (50%, inline and file sizes) from the vendors' pages; xAI, Groq, Together and Kimi from search summaries and secondary sources only (DESIGN §3, marked ▲ and ?) |
| P2 | Settle O1 (xAI) from xAI's own pages and a fixture | open |
| P3 | Owner's decisions on B1 to B16, especially B2 (fallback opt-in), B3 (budget all or nothing), B8 (price format), B12 (masking after a restart) and B16 (refuse after an unclear crash) | open |
| P6 | Settle O7: can every native provider find a batch again by a caller's id after a crash? | open |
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
| A14 | `JudgeMeter`, `ServedModelRecorder` and `LlmCallCounter` keep their guarantee for batches, and `RoutingLLMClient` hides them | the R7 wrapper tests |
| A15 | No crash point makes `weave eval --batch` submit the same batch twice | the R13 tests |
| A16 | A batched call carries its mode in call telemetry, the trace and OTel, and never counts as latency | the R14 and R15 tests |
| A17 | Fabric and inspect price a native call at its batch rate, or say the standard rate was used | the R15 tests |
| A18 | The Spring starter makes no `Batches` bean unless asked, and the one it makes keeps masking and budgets | the R16 tests |
| A19 | Batch submit, cancel and end are audited when a logger is given | the R18 tests |
| A20 | The editor, `weave doctor`, the command reference and the eval report show batch mode as designed | the R19 and R20 tests |
| A21 | Every module of the stack is either changed as designed or listed as not affected with a reason (DESIGN §6c) | review of the pull request against §6c |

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

## 3. Manual checks

| # | Check |
|---|---|
| M1 | A real `weave eval --batch` on one native provider gives the same pass and fail as without `--batch`, at the batch price shown in the estimate (the owner's estimate first) |
| M2 | Kill the JVM after submit, start again, resume from the token, read the results |
| M3 | Reading the provider table in the wiki, a developer can tell whether their provider and model batch natively, the discount, the wait, and how long the provider keeps the data |
| M4 | On a running Fabric, a `weave eval --batch` run shows its spend at the batch rate and no latency incident |
| M5 | In VS Code, the batch mode of the eval plan types the right command and the run completes |

## 4. Guards broken on purpose

Record here which test failed when each guard in TEST_STRATEGY §4 was broken. Not yet done.

## 5. Documentation to update with the code (CLAUDE.md principle 7)

`src/ai-agent4j/wiki` (a new page on batch requests, linked from `Home.md`; the providers page; the budgets page for `@batch` prices), the eval4j README and wiki, `LOOM_GUIDE.md` and `docs/guide` where `weave eval` is described, the generated command reference (`make regen` after the `--batch` flag), `docs/API_COMPATIBILITY.md` (the new package, `LLMClient.batchProvider()`, the `prices.properties` line), `docs/RELEASE_NOTES_<version>.md`, `llms.txt`, the `llm4j-eval-design` and `llm4j-workflow-guide` skills where they talk about eval cost, `docs/security/secure-by-construction.md` (batch data retention, files at the provider), the observability pages in `wiki/` and the Fabric docs (batched calls, the batch price column, latency), the Spring starter's README and configuration metadata (`llm4j.batch`), `src/loom/vscode-loom/REFERENCE.md` and `CHANGELOG.md`, the eval4j-report README, the `llm4j-loom-deployer` skill (reading batch spend on Fabric), and the specs README rows.

## 6. Results

Not started.
