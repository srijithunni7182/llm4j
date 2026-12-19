# Specs

Work that changes how agents run or what they report is **specified before it is built**. A spec is a set of short
documents in this directory, reviewed and agreed first; the code, tests and docs then follow it, and a phase is finished
only when its verification plan passes.

## The method

Every phase has a folder `NN-name/` with three documents:

| Document | Answers |
|---|---|
| `DESIGN.md` | What are we building and why; the public API (Java types and how a developer uses them); behaviour and invariants; what is out of scope; open questions |
| `TEST_STRATEGY.md` | How each requirement will be tested: levels, fixtures, fault injection, contract tests, what is deliberately not tested |
| `VERIFICATION.md` | How we decide it is done: numbered acceptance criteria, a traceability matrix (requirement → test), quality gates, manual checks, exit checklist |

Requirements in `DESIGN.md` carry stable ids (`R1`, `R2`, …) so a test and an acceptance criterion can point at them.

### The loop for a phase

1. **Spec**: write the three documents. Review them. Open questions are answered or moved out of scope; nothing starts
   with a question open that changes the API.
2. **Tests first**: write the contract and unit tests the spec calls for. They fail for the right reason.
3. **Implement** in small, decoupled pieces until the tests pass. Each piece is usable and testable on its own.
4. **Iterate on quality**: review the code against the invariants, add the fault-injection and soak tests, fix what they find.
5. **Verify**: run `VERIFICATION.md` top to bottom and tick it off. Record the result at the end of that file.
6. **Document**: update every relevant document **at the end of every sub-phase**, not just at the end of the phase (see below). A sub-phase is not done while a document still describes the old behaviour, or describes the new one as if it were finished.
7. **Ship**: a pull request. Specs stay in the repository; when the design changes, the spec changes in the same pull request.

### Documents to update at the end of every sub-phase

| Document | Update when |
|---|---|
| The feature's **wiki page** (for ai-agent4j: `src/ai-agent4j/wiki/`) | Always. Say what works now and what does not, with a status box while a feature is in progress |
| **Code samples** in that page | Always. Samples are written in a test and the page is checked against the test (see `ContextDocsExamplesTest`), so they cannot drift |
| **Javadoc** of every new public type and method | Always |
| The module's **README** and **wiki Home** (hub links and feature list) | When a new page or a user-visible capability appears |
| **`llms.txt`** (root and module) | When a new page or public API appears |
| **Stack-level pages** (root `README.md`, `wiki/Home.md`, `docs/README.md`, `docs/THE_STACK.md`) | **Once, at the end of the whole work** (decision of 2026-10-14), not per sub-phase. Each phase's `VERIFICATION.md` lists what is owed there |
| **Dependent layers' docs** (Loom guide, observability pages, Fabric) | In the phase that connects them |
| **This directory**: `DESIGN.md` if the design changed, the traceability table and results in `VERIFICATION.md`, the status table below | Always |

An in-progress feature is documented as in progress, in the same words everywhere (the wiki page's status box is the source), and the
words are removed in the sub-phase that finishes it.

### Principles

- **Java first.** Interfaces for extension points, immutable value types (records), builders for configuration, static
  factories for the built-ins, `ServiceLoader` for discovery, `@FunctionalInterface` where one method is enough, no
  reflection tricks, no framework needed. A Java developer should use a built-in with one line and plug in their own with one class.
- **Opt-in, never surprising.** Existing behaviour does not change unless the developer asks for the new behaviour. A test pins this.
- **Decoupled.** A lower layer never knows about a higher one: ai-agent4j knows nothing of Loom or Fabric; Loom knows nothing of Fabric.
- **Observable by design.** Each new behaviour reports what it did through a listener or an event, with numbers a person can act on.
- **Secrets and text stay out of telemetry** unless the detail level allows them, as in [the observability design](../loom-inspect/DESIGN.md).

## Roadmap: from the core upward

Order matters: each phase builds on the one below and is shippable on its own.

| # | Phase | Layer | What it delivers | Depends on |
|---|---|---|---|---|
| **1** | [Context management and compaction](01-context-management/DESIGN.md) | ai-agent4j | Know how full the context is; a `ContextCompactor` extension point with built-in strategies; compaction in both agent loops; overflow handling; token-aware conversation history; a model-window catalog | none |
| 2 | [Call-level telemetry](02-call-telemetry/DESIGN.md) | ai-agent4j | One event per model call (tokens, latency, finish reason, retries, fallback model); a real tool outcome and error category instead of text guessing; per-tool and per-agent statistics | 1 |
| 3 | [Loom integration](03-loom-integration/DESIGN.md) | Loom | A `context` block per agent in the script (strategy and knobs); each model's window configured outside the script; `MemoryEngine` compaction for Loom's transcript; new `TraceEvent`s for context use and compaction; budgets that know about context | 1, 2 |
| 4 | [Inspect and incidents](04-inspect-and-incidents/DESIGN.md) | loom-inspect | Mapping to OpenTelemetry records; run state for context fill, compaction and tool statistics; incidents (broken and diverted workflows, tool success rate, security: trifecta, injection, access; context nearly full, truncated answer, compaction thrash, latency spike) | 3 |
| 5 | [The Fabric page](05-fabric-ui/DESIGN.md) | loom-inspect-core, loom-fabric | Context gauge and compaction timeline; tools table with success rate and latency percentiles; thresholds on the Configuration page; model-window catalog beside the price table; simulator scenarios | 4 |
| 6 | The profile | all | A written, versioned **Loom Agent Observability Profile**; a conformance suite other runtimes can run; a proposal for the missing pieces upstream | 1–5 |
| 7 | [Classification](07-classifier/DESIGN.md) | ai-agent4j, Loom, eval4j | A `Classifier` contract with a chat-model backend and a Jev provider; a Loom `classifier`/`classify` primitive for intent routing; classifier-backed `llmJudged` in eval4j | provider SPI, 2 (telemetry) |
| 8 | [Providers and grounding](08-providers-and-grounding/DESIGN.md) | ai-agent4j, Loom, eval4j | OpenAI, xAI, Kimi, Qwen, Perplexity and a generic OpenAI-compatible provider; then provider-neutral native grounding (web search with typed citations, search budgets, audit) across all providers that offer it | provider SPI, 1, 2, 3 |
| 9 | [Review engine](09-review-engine/DESIGN.md) | Loom | `weave review`: nine default lenses (security, validity, cost and performance, reliability, prompts, observability, durability, testability, privacy) plus four optional (governance, maintainability, oversight, blast radius) in one ranked list with machine-applicable fixes; static cost, time and effects estimates; rules as data in rule packs over a small fact model (`weave rules`); `--fix`; SARIF | existing `check`, `audit`, `graph`, prices |
| 10 | [Editor experience](10-editor-experience/DESIGN.md) | VS Code, Loom | A review panel beside the graph (linked both ways), quick fixes, cost CodeLens, a semantic layer (references, rename, typed completion) from the Java parser, and `weave serve` for instant feedback | 9 |
| 11 | [Workflow tests](11-workflow-tests/DESIGN.md) | Loom | `weave test`: scripted models, tools, tasks and humans; assert the route, calls and effects; failure injection with a virtual clock; branch coverage; a Java twin (`LoomTestKit`) | graph, eval mock seams |
| 12 | [Generate from a description](12-generate/DESIGN.md) | Loom, VS Code | `weave generate`: description to plan to project, gated by check, review and generated tests before it is shown; edit mode with a review and cost delta | 9, 11 |
| 13 | [Time-travel debugging](13-time-travel/DESIGN.md) | Loom, VS Code | `weave why` (exact decisions re-derived from the journal), a stepper with step-back, `weave whatif` (replay a past run with a change), a run overlay on the graph, a debug adapter | journal, `fork`, `OverlayJournal` |
| 14 | [The production loop](14-production-loop/DESIGN.md) | Loom, Fabric, CI | `weave capture` (a real run becomes a test), `weave regress` (a change against real history), `weave gate` (CI), Fabric incident actions; masking, consent and approval built in | 11, 13 |
| 15 | [Embed and deploy](15-embed-and-deploy/DESIGN.md) | Loom, Spring | Typed Java bindings and `@LoomWorkflows`; optional typed workflow parameters; `weave deploy` to Docker, compose and Kubernetes with Fabric wired and secrets kept out | 9, Spring starter, `package` |
| 16 | [First run](16-first-run/DESIGN.md) | Loom, VS Code | `weave try` (zero keys, narrated), `weave doctor`, JBang and a launcher, an interactive `init`, `weave next` as the spine, an editor welcome view | 11, 12 |
| **17** | [Honest results](17-honest-results/DESIGN.md) | Loom, ai-agent4j, eval4j | A shared prompt that reaches the model or stops the run; no silent output limit; Gemini recency that works; degraded runs that say so; one defined workflow output that `weave run` prints and `weave eval` never judges empty; measured or estimated usage; citations that arrive | 9 to 16 |
| 18 | [Install, identity and environment](18-install-and-identity/DESIGN.md) | Loom, skills, VS Code, build | Build identity and snapshot versions; `weave doctor` finding disagreeing jars; complete skill installs and `weave tools fetch`; `weave` for coding agents in any terminal; a build that refuses half-compiled classes; a dated model catalogue and `check --online`; secrets in the store | 16, 17 |
| 19 | [Evaluation that works](19-evaluation-that-works/DESIGN.md) | eval4j, Loom | `weave eval` writing the dashboard's bundle; rubric lines with their own dimension; the By-agent recipe; splits and a sealed held-out set; verdicts with an unmatched rate; consistency and resolution; judge validation; run protocols; security corpus and probes | 11, 14, 17 |
| 20 | [The guided path and the skills](20-guided-path-and-skills/DESIGN.md) | Loom CLI, skills, VS Code | `weave preflight`; `weave next` as the roadmap and checklist for CLI, skills and editor; datasets that show who wrote and reviewed each case; the skills' rules made checkable | 16, 17, 18, 23 |
| 21 | [Editor polish](21-editor-polish/DESIGN.md) | VS Code, graph renderer, Loom | An Outline that is never blank and shows progress; a Review panel that does not jump; `set` grouped; parallel drawn as lanes; one click to a capped real run | 10, 20 |
| 22 | [CLI and language ergonomics](22-cli-and-language-ergonomics/DESIGN.md) | Loom | `weave test --classes`; quiet output; known mistakes that say their fix; `\"` in strings; variable replacement by braces; real tasks in tests; `weave fabric`; honest cost estimates | 11, 17 |
| 23 | [The evaluation design skill](23-eval-design-skill/DESIGN.md) | skills | `llm4j-eval-design`: design-first evaluation, from the owner's QA guide, writing `EVAL_DESIGN.md` and reviewing existing evaluations | 17, 18, 19 |
| 24 | [Stateless nodes and least-privilege context](24-stateless-nodes/DESIGN.md) | Loom, eval4j, VS Code | `extractor` / `extract`, a stateless field extractor in the script; one contract for internal nodes; `transcript: none \| own \| all` and `shared_prompt: none` on agents; LP08, LP09; untrusted text through the transcript in the audit (LA21) | 3, 7, 9 |
| 25 | [Reason, then extract](25-reason-then-extract/DESIGN.md) | Loom review, examples | LP10 (an agent that reasons must answer in a large schema); LR05 and LP02 reworded; a fix that splits an agent into agent and extractor; the examples migrated | 24 |
| 26 | [The policy boundary](26-policy-boundary/DESIGN.md) | Loom, eval4j, skills, VS Code | `policy` files, the `evaluator` node, `check … against … using …` with four actions; model-written values guarded at every exit once a policy exists; the leak guard; LY07; `shared_prompt` for tone, not rules | 24, 27a |
| 27 | [Approval at the boundary](27-boundary-approvals/DESIGN.md) | Loom, review, skills | every tool's effect (`none`, `reads`, `changes`), declared by the developer; `use Tool(...)` with no model; `approve` on `use` and `run`; LA02 offers the boundary first; LH03 counts every question; Human oversight on by default; LH05 | none (26 builds on its 27a) |
| 28 | [Evaluation first](28-evaluation-first/DESIGN.md) | Loom, eval4j, skills | Testability on by default, LT06 exact and medium, a notice when nothing is measured; `weave check` fails on untested extractors, evaluators and policy rules; `weave eval --requirements` and `--changed` | 24, 26, 19 |
| 29 | [Architecture you can review](29-reviewable-architecture/DESIGN.md) | docs, probes | `docs/REVIEWABLE_ARCHITECTURE.md`: Loom distils multi-agent best practice into a language that can be reviewed; the thirteen mistakes with real `weave` output; probes P9 to P17 against LangGraph, LangChain and Google ADK; the stack-level pages once | 24 to 28 |
| 30 | [Native JSON output for extractors](30-native-json-output/DESIGN.md) | core, Loom | a typed `ResponseFormat` on the request and a per-model capability; an extractor asks the provider for schema-constrained JSON where it is supported (OpenAI, xAI, Anthropic, Google, Ollama, Perplexity Agent API, Kimi, Qwen) and keeps the prompt route elsewhere; validation unchanged | 24 |
| 31 | [Prompt caching and multimodal input](31-multimodal-input/DESIGN.md) | core, Loom | Anthropic prompt caching with cached-token reporting and cache pricing; images, audio, video and PDF documents in a `Message`, written by every provider that can take them and refused (before any call) by those that cannot; a Loom `attach` clause on every statement that sends a task to a model, with files under a declared `media_root`, checks in `weave check`, a `weave audit` rule, and descriptors-only journalling | 8, 30 |
| 32 | [A2A (Agent2Agent) integration](32-a2a-integration/DESIGN.md) | core, Loom | Call another organisation's agent, and let others call yours, over the A2A protocol, as a facilitator: a version-free model, a `RemoteAgent`, a framework-neutral handler, and interfaces for the consumer's transport and `agent_channel` (no server, no default transport, no polling); Loom `remote`, `expose`, `agent_channel` and `ask`, run-time card checks, files and links through the consumer's channel, `weave card`, audit rules, and journalled exchanges ([principles](../a2a/PHILOSOPHY.md)) | 31 |
| 33 | [Starting and supervising workflows](33-async-workflows/DESIGN.md) | Loom | **Built (PR 118): v1 and v2 of the plan: `start`, `wait`, `cancel`, `steer` and `supervise` with counted rules, assertions in code and judged assertions. Declared progress, signals and `wait any` (v3) are a later phase.** Start a workflow without waiting, get a handle, and wait for, steer, cancel and notify it, so one workflow can run and supervise others; durable and journaled, bounded, with no repeated effects; the open gaps are in [VERIFICATION §3](33-async-workflows/VERIFICATION.md) ([decisions](33-async-workflows/DECISIONS.md)) | 32 |
| 34 | [Supervision, part two: closing the gaps, progress, signals and `wait any`](34-supervision-signals/DESIGN.md) | Loom | **Specified (all eighteen decisions taken by the owner); nothing built.** Closes the fifteen gaps phase 33 left (several depart from accepted decisions), then adds the v3 items phase 33 deferred: declared progress a child reports and a parent reads, durable named signals between a parent and its child (a signal is a journal entry; a waiting child is woken), and `wait any` with a journaled winner ([decisions](34-supervision-signals/DECISIONS.md)) | 33 |
| 35 | [The framework: self-describing tools and a wider tool set](35-framework-tools/DESIGN.md) | core, tools, Loom, eval4j | **Specified (all decisions taken by the owner; D23, predictions from a pre-trained model, deferred); nothing built.** A tool kind describes itself to the audit (no list of kinds in Loom), and general-purpose tools built on that: sandbox, workspace, compute, verify, scan, and optional browser, search, documents and git; eval4j gains steps and evidence ([decisions](35-framework-tools/DECISIONS.md)) | 33, 34 |
| 36 | [Integrations: making any system easy to plug in, and safe by default](36-integrations/DESIGN.md) | core, tools, Loom | **36a to 36f built (the gate at 36a was passed; no PR opened).** What is not built or not run is in VERIFICATION findings 5 to 12 and §1b (the benchmark's real runs are E4). All eighteen decisions taken by the owner. Fixes the OpenAPI and MCP integrations (no SSRF guard, a 2,000-character cut, no secrets to MCP servers, hints never wired), adds remote MCP, credential pass-in, typed command adapters, pins, `weave connect`, `use`-result replay and drift checks ([decisions](36-integrations/DECISIONS.md)) | 35 |
| 37 | [The Guide: a companion that teaches while the workflow is built](37-the-guide/DESIGN.md) | Loom CLI, VS Code, skills | **Built (37a to 37f; no PR opened); the manual checks in a real editor are owed.** A Guide in the editor that explains, shows and asks but never builds, running on the developer's existing Copilot or Claude subscription: a journey with why, what to look at, the decision and what a skip loses; a skip list; a bounded project summary; a facts and feature-moments catalogue; events and notices; read, show and steering tools behind one contract; a Copilot chat participant and a Claude Code guide agent; the builder's skills made thorough by default ([principles](37-the-guide/PRINCIPLES.md), [decisions](37-the-guide/DECISIONS.md)) | 20, 21, 23 |
| 38 | [Batch requests](38-batch-requests/DESIGN.md) | core, eval4j, Loom, inspect and Fabric, Spring, VS Code | **Final (all sixteen decisions taken by the owner, 2026-12-19); 38a to 38k built. xAI's batch API is switched on for the Grok 4 family after a recorded real batch; OpenAI, Anthropic and Gemini are built and used when declared, and stay off until a real batch is recorded (no working key).** Submit many independent requests at once through a provider's batch API (about half price, results within a window, usually 24 hours): a `Batches` entry point and an optional `BatchProvider`; native for OpenAI (and OpenAI-style servers when declared), Gemini, Anthropic and later xAI; an opt-in, bounded fallback elsewhere; embedding batches with a new OpenAI embedding provider; `batch for each` in Loom for one stateless step over a bounded list; resume from a token or the run journal, so a crash never pays twice; budgets reserved all or nothing; PII masking applied to every item; batched calls priced and kept out of latency on Fabric, which now reads the core's whole price format; a Spring `llm4j.batch` group; a batch mode in the editor | 30, 31, 33 |

Phases 24 to 29 are the **engineering discipline** program: [the overview](DISCIPLINE.md) maps the owner's list of multi-agent architecture mistakes to what the code does today, records the decisions (D1 to D46), and plans the tutorial changes chapter by chapter.

Phases 17 to 23 are the **field findings** program: [the overview](FIELD_FINDINGS.md) has the register of 65 findings from real sessions, the evidence for each, the order of work and the decisions the owner must make before building starts. Every phase's `VERIFICATION.md` starts with a step that **reproduces its findings first**.

Phases 9 to 16 are the **Loom developer experience** program: [the overview](LOOM_DX.md) has the thesis, the shared contracts, the promises and the build order.

Phases 2–6 get their own folders and specs when their turn comes. Each is specified in detail only when the one below it is
done, so that what we learn building a lower layer shapes the spec above it.

### Status

| # | Spec | Tests | Code | Verified |
|---|---|---|---|---|
| 1 | approved (decisions recorded) | all written | all done | verified (live and manual checks owed, see VERIFICATION §4); **awaiting review** |
| 2 | approved (decisions recorded) | all written | all done (2a–2e) | verified (live and manual checks owed, see VERIFICATION §4); **awaiting review** |
| 3 | approved, built | all written | all done (3a–3e) | verified (live and manual checks owed); **awaiting review** |
| 4 | approved, built | all written | all done (4a–4e) | verified (live and manual checks owed); **awaiting review** |
| 5 | approved, built | all written | all done (5a–5e) | verified (live and manual checks owed); **awaiting review** |
| 6 | not started | | | |
| 7 | approved (decisions recorded; scope for 6.1.0 set; §4.3 corrected from the real API) | 7.0 study run ([report](07-classifier/STUDY_REPORT.md)) | 7a, 7b, 7c, 7d, 7e done (contract, LlmClassifier, judge via `.classifier`, ClassifierComparison, JevProvider + recorded fixtures, resolver, Loom `intentclassify` with checks, trace, budget, audit, graph, CTK, docs, skills, example) and VS Code support; the Java port of the study (7c-live), PIT and a live Loom run are done (VERIFICATION §7.2) | verified (the only owed item is `make format-check`, whose baseline already fails); **awaiting review** |
| 8 | approved (decisions recorded; scope for 6.1.0 set; §3.2 corrected from the vendors' references) | Part A: 8a, 8b, 8b2, 8c written first and green | Part A done (8a to 8c-live): OpenAI, xAI, Kimi, Qwen, Perplexity Agent API and Orchestrator, generic kind, Loom/Spring/CTK wiring; Part B done (8d to 8h): the grounding contract, native grounding for Perplexity, OpenAI, xAI, Google and Anthropic (supported, recorded; the few Claude settings not yet recorded are listed in VERIFICATION §7.13), `ReActAgent.grounding`, Loom `grounding:`, `searches` budgets, audit LA20, eval4j citation assertions, tooling; 8k Perplexity Decisions (supported, recorded). Follow-ups done: the Phase 7 study with Perplexity Decisions, Loom `use: perplexity_decisions` and Spring wiring, `listModels` for the OpenAI family and Anthropic, Anthropic `pause_turn` (VERIFICATION §7.12). Left out: Kimi and Qwen grounding and fixtures (no key) | Verified (VERIFICATION §7); **done, not released** (no version bump, no PR) |
| 9 | draft for review | not started | not started | not started |
| 10 | draft for review (built to its recommendations, OPEN_ITEMS D10) | 10a to 10e written first and green | all done (10a to 10e): `weave serve`, the review panel in three layouts with triage, the semantic layer, degraded modes, accessibility and latency gates | verified (VERIFICATION §7); the manual checks in VS Code are owed; **awaiting review** |
| 11 | draft for review | not started | not started | not started |
| 12 | draft for review | not started | not started | not started |
| 13 | draft for review | not started | not started | not started |
| 14 | draft for review | not started | not started | not started |
| 15 | draft for review | not started | not started | not started |
| 16 | draft for review | not started | not started | not started |
| 17 | draft for review | not started | not started | not started |
| 18 | draft for review | not started | not started | not started |
| 19 | draft for review | not started | not started | not started |
| 20 | draft for review | not started | not started | not started |
| 21 | draft for review | not started | not started | not started |
| 22 | draft for review | not started | not started | not started |
| 23 | draft for review | not started | not started | not started |
| 24 | draft for review (decisions recorded; LP09 narrowed, see VERIFICATION §7) | 24a to 24d written first and green | 24a to 24d built (see VERIFICATION §7) | not verified (native JSON mode deferred; manual checks M1 to M4 owed) |
| 25 | draft for review (decisions recorded; examples partly migrated, see VERIFICATION §7) | 25a to 25e written first and green | 25a to 25e built (LP10, the split fix, examples partly migrated, starter 16, bounded fan-out with LR13 and the incident) | not verified (manual checks M1 to M3 owed; PIT entries for the new facts not added) |
| 26 | draft for review (decisions recorded) | written alongside the code; guards removed by hand | built except the items in VERIFICATION §7 (R16 cost, incidents, `add-policy`); awaiting the independent review (REVIEW_GUIDE.md); not done | not done |
| 27 | draft for review (decisions recorded) | 27a and 27b written and green | 27a (tool effects), 27b (`use`, `approve` on a step) and 27c (review: oversight on, LH05, LH06, LR11) built, gaps in docs/specs/27-boundary-approvals/VERIFICATION.md §7; 27d (starter 07, teaching) and 27e (routing within limits) built | not started |
| 28 | draft for review (decisions recorded) | 28a to 28e written and green | 28a to 28e built (louder, the gate, `--requirements`, `--changed` with false-alarm rate and CI file, the judge, LR12 and LR14); gaps and deviations in docs/specs/28-evaluation-first/VERIFICATION.md §7 | not started |
| 29 | draft for review (decisions recorded) | 29a to 29d written and green | 29a to 29d built (nine probes P9 to P17 on Loom, LangGraph, LangChain and the Python Google ADK; `docs/REVIEWABLE_ARCHITECTURE.md` with generated output; `WHY_LLM4J.md` rows; the stack-level pages; the article); see VERIFICATION §7 | not verified (manual checks M1 to M4 owed; probes rerun from a clean machine owed) |
| 30 | draft for review (decisions N1 to N9 followed as proposed; Gemini schema field open) | 30a written and green | 30a to 30c and 30e built (request field, capability, schema, extractor wiring, OpenAI and xAI chat and Responses, Perplexity Agent API, Anthropic, Ollama); Google added after a live probe; Kimi/Qwen not switched on; deviations in docs/specs/30-native-json-output/VERIFICATION.md §7 | not verified (live fixtures recorded for OpenAI, xAI, Anthropic, Perplexity, Google and a local Ollama; manual check M1 owed) |
| 31 | draft for review (D1 to D4 and D6 taken by the owner; D5, D7 to D10 proposed) | 31a to 31d written first and green | 31a built (prompt caching, cache rates in prices, `ReActAgent` default, Loom `cache: false`); 31b built (media model, sniffing, limits, capabilities, client refusal); 31c built (writers for Anthropic, OpenAI chat and Responses, Google, Ollama; per-model capabilities; live-confirmed on Anthropic, Gemini, OpenAI and xAI); 31d built (masking refuses unscanned media, token estimates, `ReActAgent.run` with media, compaction names the media it removes; the Loom `guard` spelling is in 31e); 31e built (the `attach` clause, `media_root`, the file resolver, the runtime for `delegate`, `broadcast`, `handoff`, `extract` and `human_prompt`, `weave check`, journal and replay checks, audit rule LA23, the graph badge, the `media: unscanned` guard spelling); 31f built (docs, editor grammar and hover, compatibility-kit scenario, `mutation-media` profile at 98%) | partly verified (P2/P3 and M7 done live on 2026-11-06 for Anthropic, Gemini, OpenAI and xAI; Kimi, Qwen and Ollama not confirmed; see docs/specs/31-multimodal-input/VERIFICATION.md §7) |
| 32 | draft for review (all decisions D1 to D31 taken by the owner in discussion) | 32a written and green (code) | 32a and 32b built (model, guards, `RemoteAgent`, helper, mock agent, handler, card builder, `AgentTaskRunner`, docs set); 32c partly built (syntax, `weave check`, and the calling runtime; the ecosystem surfaces are not); 32d to 32f not started | not verified against any third-party implementation; see VERIFICATION §7 |
| 33 | final (all decisions for the phase taken by the owner; D6, D7 and the progress and signal halves of D22 deferred to v3) | the kill-point test and the guard tests written first | v1 and v2 built (33a to 33h, PR 118); v3 not started; open gaps in VERIFICATION §3 | CI green on JDK 17 and 21; nothing at E4: the 60-second demo (starter 18) is still the owner's to run by hand with a real key; see VERIFICATION §1b |
| 34 | final (all eighteen decisions taken by the owner) | not started | nothing built | not verified; see VERIFICATION §0 for what was read and what is still to read (P1 to P10) |
| 35 | final (all decisions taken by the owner; D23 deferred) | not started | nothing built | not verified; see VERIFICATION §0 for what was read and what is still to read (R1 to R15) |
| 36 | final (all eighteen decisions taken by the owner) | 36a's guard tests, each broken once afterwards (the MCP client's were written first; the openapi module's code came before its tests) | 36a to 36f built (PR not opened) | E1 to E3, one integration run (Docker), nothing at E4; see VERIFICATION §1b; R1 to R18 read (R9 to R12, R14, R16, R17 in 36c to 36f) |
| 37 | final (all nineteen decisions taken; D8 and D10 changed by the owner after the reads) | written with the code; two guards broken by hand; eleven judged scenarios recorded and replayed | 37a to 37f built (deviations in VERIFICATION §7) | E1 and E2 met; M1 to M3 (real Copilot, real Claude Code, a newcomer) owed; see VERIFICATION §7 |
| 38 | final (all sixteen decisions taken by the owner; B5, B10, B11, B12 and B13 changed from the draft) | 38a's tests written first, then the code; two guards broken by hand | 38a to 38k built (the core, wrappers, OpenAI, Anthropic, Gemini and xAI formats, telemetry and audit, `submitOnce`, eval4j and `weave eval --batch`, `batch for each`, the trace, inspect and Fabric prices, Spring, the editor, `weave doctor`, the docs and skills); B12 found moot; cancel and supervise of `batch for each`, `keepProviderFiles` and whole-workflow eval batching not built | verified per phase (VERIFICATION §6); xAI checked live (spend under $0.01); OpenAI, Anthropic and Gemini against stand-in servers only; §0 P2 and P8 done, P1 and P6 partly, P4 and P7 open |
