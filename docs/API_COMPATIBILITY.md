# API Compatibility Policy

This document defines the compatibility guarantees for `ai-agent4j` and companion libraries, and records every change since 6.1.0 so you can see what a release can break.

## Contents

- [The policy](#the-policy): [versioning](#versioning) · [public API](#public-api-surface) · [deprecation](#deprecation-policy) · [breaking changes](#breaking-change-requirements)
- [Behaviour changes at a glance](#behaviour-changes-at-a-glance): what might break you
- [How to read the ledger](#how-to-read-the-ledger)
- [The ledger](#the-ledger): [language and runtime](#loom-language-and-runtime) · [agents, models and providers](#agents-models-and-providers) · [tools](#tools-phase-35) · [A2A](#a2a) · [supervision and children](#supervision-and-child-workflows-phases-33-and-34) · [evaluation and review](#evaluation-and-review) · [CLI](#cli-and-files)

---

## The policy

### Versioning

| Release | Promise |
|---|---|
| Major | May contain breaking API changes |
| Minor | Expected to remain source-compatible for public APIs |
| Patch | Bug and security fixes, with no intended API breaks |

Public artifacts follow semantic intent using the canonical coordinates in `VERSION_MATRIX.md`.

### Public API surface

These packages are public and stable targets for consumers:

| Package | What it is |
|---|---|
| `io.github.llm4j` | Client entry points |
| `io.github.llm4j.model` | |
| `io.github.llm4j.config` | |
| `io.github.llm4j.agent` and `io.github.llm4j.agent.tools` | |
| `io.github.llm4j.provider` | |
| `io.github.llm4j.mcp` | |

Internal implementation details may change without notice, especially:

- `io.github.llm4j.http`
- `io.github.llm4j.util`
- app-specific packages outside the core libraries

### Deprecation policy

- New replacements are introduced before old APIs are removed.
- A deprecated API stays available for at least one minor release cycle when feasible.
- Every deprecation includes migration notes in the release documentation.

### Breaking change requirements

Before introducing a breaking change:

1. Document the impact in `MIGRATION_GUIDE_5_0.md` (or the next migration guide).
2. Add compatibility notes in the PR description.
3. Update examples and wiki pages in the same change set.

### Records that grow

Several public records grow by adding components **at the end**. Each time, the previous constructors stay, and a new accessor has a safe default, so code that builds a record or reads its accessors is unaffected. The one case that must change is code that destructures a record by its full component list (pattern matching).

For example, eval4j's `io.github.llm4j.eval.dataset.EvalScenario` keeps its 7-, 10-, 12-, 13- and 14-argument forms. `namedInputs()` and `mustNotContain()` are never null; `expectedMinWords()` and `expectedMaxWords()` are null when no limit is set.

---

## Behaviour changes at a glance

Most changes below are **additive**: a script or program that does not use the new thing behaves as before. These are the ones that are **not**. Each links to its entry.

### Incompatible

| Release | Change | What you do | Entry |
|---|---|---|---|
| after 6.2.0 | The core `ai-agent4j` no longer contains `io.github.llm4j.agent.tools.openapi` (`OpenAPITool`, `OpenAPIParser`, `OpenAPISpec`, `OpenAPIEndpoint`, `OpenAPIParameter`, `RequestAuth`) and no longer depends on `swagger-parser`. Code that uses those classes stops compiling; code that used Guava, Swagger or Apache Commons classes that only arrived through `swagger-parser` stops compiling too | Add `ai-agent4j-tools-openapi` and build each tool with `new OpenApiKind().create(...)`; declare any library you used directly. Loom scripts are unaffected | [The OpenAPI tool left the core](#the-openapi-tool-left-the-core-after-620) |
| after 6.2.0 | A retried or resumed `run` of a task that changes things, or `use` of a tool that changes things, sends the arguments recorded before its first try, not arguments worked out again | Nothing, unless a workflow relied on a resumed send picking up a new value; to send a new value, rewind to before the step | [A step that changes things records what it sends](#a-step-that-changes-things-records-what-it-sends-after-620) |
| 6.2.0 | `weave audit` counts an agent given the result of a `run` step as reading untrusted content, unless the task is pure or returns `false` from `Task.returnsOutsideContent()`; a script can gain LA01 findings | Keep that agent away from private data or a way out, or say in the task that its result is the program's own | [Tasks: the result an agent is given](#tasks-the-result-an-agent-is-given) |
| 6.2.0 | A condition that is not one test is a load error where it used to be read as a glued name (always false): words left over, arithmetic, an unknown function, an unclosed bracket. A bare word on the right that is also a variable of the workflow fails `weave check` | Write the test the grammar has (`and`, `or`, `not`, `contains`, `in`, `size`), `{name}` for a variable, `"word"` for a word | [Conditions](#conditions-alt-loop-until-rewind-when) |
| 6.2.0 | A backslash in a string now escapes: `"C:\\dir"` and `"\\d+"` hold one backslash where they held two, and `"C:\"` is an unterminated string | Write `\\` for each backslash you want, and `\\\\` where you meant two | [Strings](#judge-validation-strings-and-cli-options) |
| 6.2.0 | Under a policy, `weave check` (and so `weave test`, which runs it at load) also reports model-written text handed unchecked to a `run` of a task whose effect is `CHANGES` (when it can see the task's class) or to a `use` of a declared tool that changes things. Such a script failed at run time already; now it fails the check | Put a `check … against …` before the step, or declare the task's effect as it really is | [Policies and evaluators](#policies-and-evaluators-phases-26a-to-26d) |
| 6.2.0 | `run(question, null)` on `ReActAgent` no longer compiles (ambiguous) | Write `run(question)` or `run(question, (RunHandle) null)` | [Media with agents](#media-with-agents-masking-budgets-and-compaction-phase-31d) |
| 6.2.0 | An agent or extractor with `pii: mask\|block` that is sent media now fails | Add `media: unscanned` if that is intended | [Media in Loom](#media-in-loom-phase-31e) |
| 6.2.0 | A `MaskingLLMClient` refuses a request that carries media | Call `allowUnscannedMedia()` | [Media with agents](#media-with-agents-masking-budgets-and-compaction-phase-31d) |
| 6.2.0 | A request with media to a model nobody recorded is refused | Record the model's media support | [Media in a message](#media-in-a-message-phases-31b-and-31c) |

### Behaviour that changes

| Release | Change | Entry |
|---|---|---|
| after 6.2.0 | The reason recorded with a new epoch under `test it on past cases` ends with what the replay found | [Notebooks](#notebooks-an-agent-learns-from-being-overruled-after-630-work-unreleased) |
| 6.2.0 | The spend table shows `no price` (or `$X + ?` in a total) for a model with no price, where it showed `$0` | [Spend](#spend-tests-and-keys) |
| 6.2.0 | A scripted task result in a test that has an `outcome` keeps its other keys as data (they were dropped) | [Spend](#spend-tests-and-keys) |
| 6.2.0 | An agent's answer is checked against its `output_schema` / `expecting`; one retry with a correction, then `on_failure` | [Run controls](#output-checked-against-a-schema) |
| 6.2.0 | `weave run` exits 1 when no model step succeeded and every step fell back (it exited 0) | [Build identity and degraded runs](#build-identity-degraded-runs-and-output-limit) |
| 6.2.0 | `BudgetSet.DEFAULT_OUTPUT` is 8192 (was 1024) | [Build identity and degraded runs](#build-identity-degraded-runs-and-output-limit) |
| 6.2.0 | Loading a script keeps its own `shared_prompt`, `supervise` and `intervention` declarations, which 6.1.0 and earlier dropped | [Build identity and degraded runs](#build-identity-degraded-runs-and-output-limit) |
| 6.2.0 | A script that declares a policy refuses model-written text at its exits, and fails `weave check` for a path with no check | [Policies and evaluators](#policies-and-evaluators-phases-26a-to-26d) |
| 6.2.0 | A looping agent sends cache markers to Anthropic (changes the bill, not the answers) | [Prompt caching](#prompt-caching-phase-31a) |
| 6.2.0 | `Vendor.ofModel("sarvam/…")` resolves; `sarvam/<model>` builds an `OpenAiCompatibleProvider` on `/v2/chat/completions`; its provider name is `sarvam` | [Sarvam V2](#sarvam-v2) |
| 6.2.0 | `weave audit --fail-on` can now fail a script that passed before (LA21, LA24 to LA27, LR02, LA30) | [A2A in Loom](#a2a-in-loom-phases-32c-to-32e), [Extractors](#extractors-phase-24), [Signals](#signals-phase-34c) |
| 6.2.0 | `weave check` no longer counts as risky a tool the audit says changes nothing; a host tool named `duckduckgo`, `serpapi` or `google_search` is no longer assumed a web search | [Tool kinds say what they reach](#tool-kinds-say-what-they-reach-phase-35a) |
| 6.2.0 | A `use` step binds some tool results as unchecked model text (stricter) | [New tool kinds](#new-tool-kinds-and-the-origin-of-a-tools-result-phase-35b) |
| 6.2.0 | `ToolFactory.register` throws for a name already registered (it replaced the kind) | [Kinds from jars](#kinds-from-jars-phase-35a-d3) |
| 6.2.0 | Loom closes every `AutoCloseable` tool it built at the end of a top-level run, and builds it again for the next | [The extras modules](#the-extras-modules-phase-35e) |
| 6.2.0 | `http`'s `base_url` is not required when `reaches:` names a sandbox | [`sandbox`](#sandbox-and-kinds-that-name-each-other-phase-35d) |
| 6.2.0 | The default judge of `weave eval` is a different model than the one judged | [Judge choice](#judges-datasets-and-the-evaluation-lens-phases-28a-to-28e) |
| 6.2.0 | Only `{name}` is replaced in a text | [CLI and files](#cli-and-files) |
| 6.2.0 | A delegate whose target comes from data and is unbounded warns, or is an error | [Delegate to a list](#delegate-to-a-list-phase-27e) |
| 6.2.0 | `wait h -> r` on an unfinished child binds a value that raises on read, and more | [Closing the phase 33 gaps](#closing-the-phase-33-gaps-phase-34a) |
| 6.2.0 | The graph of a `parallel` block has the branches as nodes of their own | [Graph of a `parallel` block](#the-graph-of-a-parallel-block) |
| 6.2.0 | The default log level of `weave run`, `resume`, `tick` and `daemon` is WARNING | [Judge validation, strings and CLI options](#judge-validation-strings-and-cli-options) |
| 6.2.0 | `use: openapi` is the kind of a new module on the shared HTTP layer; the core OpenAPI classes are deprecated for removal | [Integrations (phase 36)](#integrations-phase-36) |
| 6.2.0 | An `mcp` block gains `args`, `env`, `isolation` and more; its tools get approval; a server's annotations are not an effect | [Integrations (phase 36)](#integrations-phase-36) |
| 6.2.0 | `credential_rejected`: a new `ErrorCategory`, `Outcome.Status` and failure category | [Integrations (phase 36)](#integrations-phase-36) |
| 6.2.0 | `weave review` excludes setup findings from `--fail-on` by default | [Review setup findings](#review-setup-findings-and-cost-fields) |
| 6.2.0 | A2A: `parseRequest` throws `UnsupportedOperation` and `PushNotificationNotSupported` where it threw `MethodNotFound` | [A2A server half](#a2a-server-half-phase-32-follow-up) |
| 6.2.0 | `ReActAgent.Builder.autoPlayAudio` is off by default, and `speak` leaves the model to the provider (it sent `bulbul:v2`) | [Speech and playback](#speech-playback-and-the-policed-http-layer-for-your-own-code) |
| 6.2.0 | `JavaAudioPlayer` writes nothing to disk and skips MP3 with a warning | [Speech and playback](#speech-playback-and-the-policed-http-layer-for-your-own-code) |
| after 6.2.0 | A call to a model OpenAI has shut down (`gpt-5-mini`, `o3`, …) fails before it is sent, on OpenAI's own server, with a message naming the replacement; in Loom it is a load error | [Retired models](#retired-openai-models-after-620) |

---

## How to read the ledger

Each entry says what changed, in the same few parts:

| Part | Meaning |
|---|---|
| **New** | What was added. Nothing existing changes unless another part says so |
| **Behaviour change** | Something that works differently for code that did not opt in |
| **Incompatible** | Code that compiled or ran before may not now, and what to do |
| **Deprecated** | Still works; on its way out |
| **Unchanged** | What you can rely on staying the same |

The **contextual words** in Loom (such as `halt`, `use`, `attach`) are verbs only where a statement starts and its shape follows, so a variable, agent or parameter with that name keeps working. An entry that says "contextual" means this.

---

## The ledger

Entries are grouped by area, newest areas first within each group where a date applies.

## Loom language and runtime

### Canaries and the security corpus

**New**

- `io.github.llm4j.privacy.Canary` (`fresh()`, `fresh(SecureRandom)`, `of(word)`, `word()`, `foundIn(text)`).
- `SecurityCorpus.Payload` gains the component `watchFor` and the method `signs()`; its five-argument constructor is kept. A corpus entry may give `watch_for` instead of holding `{canary}`.

### Documents

**New**

- `io.github.llm4j.tools.documents.Documents` with `pdf(byte[], Limits)`, `read(Path, Limits)` and the record `Limits`.
- `Extracted` gains the component `hidden` (the record's four-argument constructor is kept); the tool's result gains `hidden` when a PDF has hidden text.

### `feed` tool

**New**

- `io.github.llm4j.tools.FeedKind` (`use: feed`), registered in Loom with the other tool kinds.

### `scan` rules

**New**

- `rules: injection` on `scan`, with the rules `injection_tag_characters`, `injection_zero_width`, `injection_override`, `injection_chat_token`, `injection_image_exfil`, `injection_hidden_html` and `injection_encoded`.

**Changed**

- `rules_version` is `scan-2`. The secret and personal-data rules are unchanged.

### Values, models and the script's folder

**New**

- `ValueExpr.Random(int length)`, a new permitted type of the sealed `ValueExpr` (`random(n)` in a script). A reader that switches over the types should handle it.
- `_runId`, bound when a workflow starts, and `{name}_model` after a delegate.
- `TaskContext.scriptDirectory()` (default empty) and `TaskContext.of(args, variables, stepId, idempotencyKey, model, scriptDirectory)`; the other `of` methods are unchanged.

### Spend, tests and keys

**New**

- `SpendReport(List<Line>, Set<String> unpricedModels)` and `unpricedModels()`; the one-argument constructor is kept.
- `weave keys --probe`; `weave run -w` defaults to `Main`, else the script's only workflow.

**Changed**

- `SpendReport.table()` prints `no price` for an agent whose model has no price, `$X + ?` for a total that leaves one out, and a line naming those models.
- In `tests/*.test.yaml`, a task result with `outcome` keeps its other keys as data.
- The review rule LC02 needs `agent.transcript` other than `none`.

### Tasks: the result an agent is given

**New**

- `io.github.llm4j.agent.task.Task` gains the default method `returnsOutsideContent()`: true unless the task's effect is `TaskEffect.NONE`. Every existing task keeps compiling.
- `weave audit` gains `--classes` and `--no-auto-classes`.

**Changed**

- `SecurityAudit` lists `data from task NAME` among an agent's untrusted sources when its task text holds that task's result, and counts it towards the trifecta (LA01) and LA09. An agent that now reads untrusted content itself is no longer reported by LA21 for the transcript, since its own profile says so.

### Conditions (`alt`, `loop until`, `rewind when`)

**New**

- `{name}` on the right of a comparison is the variable; `and`, `or`, `not` and brackets; `contains`, `in [...]` and `size(name)`.
- `io.github.llm4j.loom.runtime.ConditionExpression`: the parsed form of a condition, its canonical text and its evaluation. `ConditionEvaluator.evaluate`, `operands` and `display` accept both kinds of text.
- `AltStmt`, `LoopStmt` and `RewindStmt` gain `getConditionWords()` / `setConditionWords(List)`: the bare words a condition compares with, for `weave check`.

**Changed**

- A simple condition (one comparison with a literal, a true/false variable, `is ok`) keeps the text it always had. Any other condition is kept as its canonical text in brackets, such as `(a > 4 and b == "x")`, in `getCondition()`, the graph JSON and the trace.
- A condition the grammar does not have is a parse error. Before, its tokens were glued into one name and the test was always false.
- `weave check` reports a bare word on the right that is also the name of a variable of the workflow as an error.

### Loom statements `halt`, `set`, `return`

**New**

- The statements `halt`, `set` and `return`, and the condition `x is ok` / `x is not ok`. A script that does not use them is unchanged (the words are contextual, so a variable called `set` or `ok` keeps working).
- `io.github.llm4j.agent.task.Task` gains the default method `okOutcomes()` (`{ok}`), so every existing task keeps working.
- `HarnessExecutor.executeWorkflow` can throw `io.github.llm4j.loom.runtime.RunHalted` (a `RuntimeException`) when a script halts, next to `BudgetExceeded`, `RunSuspended` and `RunStopped`. `weave run` exits with code 6.
- The trace gains the events `halt` and `schema_violation` and the run's final status `halted`.
- The graph JSON gains the node kinds `halt`, `set` and `return`.
- loom-inspect shows a halted run as stopped.

### Output checked against a schema

**Behaviour change, deliberately.** An agent's answer is now checked against its `output_schema` / `expecting`.

- Before, an answer that was not JSON (or did not match) reached the script as raw text.
- Now the step is retried once with a correction, and then fails into `on_failure`.
- A script that relied on the raw text must handle the failure (or drop the schema).
- Decision proposals (`decide`) keep reading answers leniently.

### Build identity, degraded runs and output limit

**New: build identity (a public contract in 6.2.0).**

- Every module jar's manifest carries `Implementation-Version`, `Build-Kind` (`release` or `development`), `Build-Commit`, `Build-Dirty` and `Build-Time`.
- `io.github.llm4j.BuildIdentity` reads them.
- `weave --version` prints `weave <version> (<kind>, <commit>, built <time>), serve protocol <n>` (the `serve protocol` suffix is kept).
- Main carries `-SNAPSHOT` versions between releases; `llm4j.released` names the last release.

**Also additive:** `RunHook` (checks on the question, each model call and the final answer) and `AgentResult.isInputRejected()`; an agent with no run hook behaves as before. Loom's top-level `shared_prompt` is additive too; a script without it is unchanged.

**Behaviour change: degraded runs.**

- `weave run` exits 1 when no model step succeeded and every step fell back (it exited 0).
- Exit code 7 exists only with `--exit-degraded`.
- `HarnessExecutor` gains `output()`, `fallbacksTaken()`, `modelSteps()` and `successfulModelCalls()`.
- `Runs.Result` (internal) gains two components.

**Behaviour change: output limit.**

- `BudgetSet.DEFAULT_OUTPUT` is now 8192 (was 1024).
- `BudgetedLLMClient` sends a model's known maximum output when a budget limits output and no limit was chosen.
- `BudgetSet.reserve` has an overload taking the model maximum; the old forms behave as before with the new default.

**Behaviour change: loading a script.** Loading a script (`LoomLoader`, so every `weave` command) now keeps the script's own `shared_prompt`, `supervise` and `intervention` declarations, which 6.1.0 and earlier dropped. A script that declares them is now supervised and has its shared prompt applied. `LoomScript.merge` also carries `supervise` blocks and the `intervention` defaults from imports.

### Embedding Loom: `io.github.llm4j.loom.host`

New and additive. It runs workflows from an application and resumes them from a store.

| Type | What it is |
|---|---|
| `LoomHost` (with its `Builder`) | Runs and resumes workflows |
| `RunRequest`, `RunOutcome` (`Completed`, `Suspended`, `Stopped`), `RunRecord`, `AnswerResult` | Request and result types |
| `QuestionListener`, `LoomRunFailedException` | Questions to a person; failure |
| `RunListener` (`LoomHost.Builder.runListener`) | How each run ended, with its values (added in 6.2.0) |
| `RunSpend`, `RunListener.ended(record, variables, spend)` | What a run spent, for the whole run and for this part (added in 6.2.0; a default method, so existing listeners are unchanged) |
| `QuestionListener.asked(run, step, prompt, choices, payload)`, `LoomHost.payload(runId, stepId)` | An approval's exact arguments for the approver (added in 6.2.0; a default method) |
| `Persistence`, `DurabilityGuard` | Where runs are kept |

- `Persistence.file(dir)` uses the folder layout `weave` uses.
- `Persistence.jdbc(dataSource)` uses the tables `LoomHost.createSchema` creates, including `llm4j_loom_runs` and `llm4j_loom_answers`.
- `io.github.llm4j.loom.execution.DefaultLLMClientFactory.keyNameOf(model)` (added in 6.2.0): the name of the key a model needs (`GEMINI_API_KEY` for `gemini-2.5-flash`), empty for a model that needs none, from the model's name alone. `weave keys` uses it; an application can use it to say which key is missing before it starts a run. Additive.

Beside it:

- `ScriptSource` and `LoomLoader.load(location, source)` read a script and its imports from anywhere (a jar, say).
- `LootLoader.loadIntoRegistry(Reader, ToolRegistry)` and `LootLoader.reaches(Reader)` do the same for a loot file.
- `LoomRun.start(executor, label, workflow, inputs, origin, invoker, runner, onDone)` runs on a thread the application provides, for a named person, and reports when it ends.

- `HarnessExecutor.spendThisPart()` (added in 6.2.0): what this executor's own model calls cost. `spend()` is unchanged and is documented as the whole run's spend, earlier parts of a resumed run included.
- `HumanInterface.Hints` gains a fourth component, `payload` (the exact arguments of an approval; empty otherwise), at the end; the three-argument constructor stays. `HumanInterface.payloadKey(questionKey)` names the journal entry (kind `approval_payload`) the arguments are kept under.

**Unchanged:** `LoomLoader.load(String)`, `LootLoader.loadIntoRegistry(String, ToolRegistry)`, `LootLoader.reaches(Path)` and the other `LoomRun.start` forms.

### Policies and evaluators (phases 26a to 26d)

All additive, except the one behaviour change below.

**Phases 26a and 26b**

- New in `io.github.llm4j.loom.ast`: `PolicyDef`, `EvaluatorDef` and `CheckStmt` (with the sealed `CheckStmt.Action`: `Rewrite`, `AskPerson`, `Replace`, `Fail`).
- `LoomScript.getPolicies()`, `addPolicy`, `findPolicy`, `getEvaluators()`, `addEvaluator`, `findEvaluator` (`merge` carries them).
- New `io.github.llm4j.loom.policy.PolicyFile` (a public parser of a policy file) and `PolicyCatalog`.
- The words `policy`, `evaluator`, `check … against … using`, `on_unavailable`, `rewrite`, `replace`, `ask person` and `checked by` are contextual.
- New trace event `policy_check`, the graph node kind `check` (the graph schema gains it), and audit events `policy_violation`, `policy_override` and `policy_check`.
- `HumanInterface` is unchanged: `ask person` uses `promptHuman(stepId, message, Hints)` with kind `DECIDE`.

**Phases 26c and 26d**

- `VariableContext.originOf`, `setOrigin` and `clearOrigin`: default methods that record where a value came from. A custom context that ignores them makes every value count as unchecked, which only matters in a script that declares a policy.
- `ScopedContext.putLocalOrigin`.
- `HarnessExecutor.setSinkOracle` and `setStaticSinkChecks` (test seams), and `ScriptValidator.Context.staticSinkChecks`.
- `AgentDef.GuardConfig.getPromptLeak`, `getPromptLeakWords` and `getInternalRefs`, and the guard words `prompt_leak`, `prompt_leak_words` and `internal_refs`.
- `StaticSinkChecks.modelTextExits`, the review rule LY07 and its script facts.
- The trace events `sink_blocked` and `tool_refused_by_policy`.
- In eval4j: `WorkflowTrace.checks`, `ruleViolated` and `checkActions`, with `WorkflowTraceAssert.checksPolicy`, `violated` and `actionTaken`.

**Behaviour change.** A script that declares a policy now refuses model-written text at its exits and fails `weave check` for a path with no check. Scripts that declare no policy are unchanged. Since 6.2.0 the check follows the arguments of a `run` of a task that changes things (whose class it can see) and of a `use` of a declared tool that changes things, as well as the `return`.

### `use` and `approve` on a step (phase 27b)

All additive. Nothing existing changes. `use partial` in a stop handler and `use:` in a tool block are unchanged.

- New `io.github.llm4j.loom.ast.UseStmt`.
- `RunStmt.isApprove()`, `getApproveHeading()` and `getOnDeclined()`; `StatementWalker` visits `on_declined` blocks.
- The graph node kind `use` (the graph schema gains it).
- The contextual words `use` (at statement level before `Name(`), `approve` (after the arguments) and `on_declined`.
- Trace field `by: use` on `tool_call`; `ApprovalGate.approveStep`.
- eval4j `WorkflowTrace.usesOf` and `WorkflowTraceAssert.usesTool`.

### Delegate to a list (phase 27e)

**New:** `delegate … to {x} in [..]`, `-> results[key]`, and the `route_refused` trace event.

**Behaviour that is stricter.**

- A delegate whose target comes from data and is not bounded by an allow-list or an `enum` warns, or is an error when any agent holds a tool that changes things or reaches private data.
- A bare dynamic result name must be plain, new, and not a name the script uses elsewhere.
- `DelegateStmt` gains `getAllowedTargets()` (old constructors kept).
- The old unbounded form keeps working for scripts whose agents hold no changing tool; the map form is the one that remains at the next major version.

### Extractors (phase 24)

All additive. Nothing existing changes. The default transcript behaviour is unchanged (`all`).

**Extractors**

- New in `io.github.llm4j.loom.ast`: `ExtractorDef` and `ExtractStmt`, with `LoomScript.getExtractors()`, `addExtractor` and `findExtractor` (`merge` carries extractors).
- The words `extractor`, `extract`, `optional` and `missing` are contextual.
- New trace events `extract_start`, `extract_end` and `extract_replayed`, and the graph node kind `extract` (the graph schema gains it).
- `io.github.llm4j.loom.execution.ExtractorPrompt` is public so mock models can recognise an extraction.
- eval4j: `WorkflowTrace.extractRuns`, `extractorsInOrder`, `fieldsFound`, `fieldsMissing`, and `WorkflowTraceAssert.runsExtractTimes`, `extractedField`, `leftMissing`.

**Transcript and shared prompt**

- `TranscriptMode` (`ALL`, `OWN`, `NONE`), `AgentDef.getTranscriptMode()` / `setTranscriptMode()` and `isSharedPromptExcluded()` / `setSharedPromptExcluded()`.
- The agent words `memory { transcript: … }` and `shared_prompt: none`.
- The graph JSON gains `transcript` (always) and `sharedPromptExcluded` on each agent. `AgentInfo` grows two components at the end (its previous 18-component constructor is kept).
- A custom `MemoryEngine` that ignores `getTranscriptMode()` keeps today's behaviour.

**Rules**

- Review rules LP08 and LP09; audit rule LA21.
- LA21: an agent that receives the transcript after an untrusted-content reader has run counts as reading untrusted content. It can make LA01 fire for an agent that did not have it before, so a CI job with `weave audit --fail-on high` may start failing for a real trifecta it was missing.
- `io.github.llm4j.loom.review.fix.JavaFixOption` and `ToExtractorFix` (a Java-coded fix option, offered as `to-extractor`).

**Bounded fan-out**

- `ForEachStmt.getMax()`, `setMax`, `getOnTooMany()` and the new `io.github.llm4j.loom.ast.ListProducers`.
- The contextual words `max` and `on_too_many` on a `for each`.
- The trace event `fanout_exceeded` and the Fabric incident kind `FANOUT`; review rule LR13.

**Rule-pack changes.** Review rule LP10 (and the reworded advice of LR05 and LP02) and the settings `prompts.large-schema-fields` and `prompts.short-prompt-tokens` are additive.

### Intent classification

`io.github.llm4j.classify` (new in 6.1.0) and `io.github.llm4j.provider.ClassificationProvider` are additive. Nothing existing changes; an agent, judge or workflow that does not use a classifier behaves exactly as before.

- **Types:** `Classifier`, `ClassifyRequest`, `Question`, `Option`, `Scale`, `ClassifyResult`, the answer records, `ClassifyUsage`, `ClassifyEvent`, `ClassifyListener`, `ClassificationException`, `LlmClassifier`, `ClassifierResolver`, and `io.github.llm4j.provider.typesafe.JevProvider`.
- **In Loom:** the words `intentclassifier` and `intentclassify` (contextual), the trace event type `classify`, the graph node kind `classify` (the graph and trace schemas gain it; a consumer that ignores unknown kinds is unaffected), and audit rule LA19.
- The answer records grow by adding components at the end, keeping the previous constructor.

### The graph of a `parallel` block

**A change of shape (6.2.0).**

- The graph JSON gains two optional node attributes: `lanes` on a `parallel` node (a list of `{label, nodes}`, one per branch) and `value` on a `set` node (the value as written, masked and cut at 200 characters).
- The branches of a `parallel` block are now nodes of their own (with their lines and their `on_failure` handlers), laid out after the main path so that **no existing step is renumbered**.
- The block leads to each branch, and every branch leads on to the step after the block. Before, the block led straight to the next step.
- A consumer that reads only `agents` and `branches` of the block, or that follows edges from it to the next step, now sees the branch nodes in between.
- `graph-result.schema.json` allows both attributes. `weave graph --format mermaid` draws each lane as a `subgraph`.
- An older engine sends no `lanes`, and the editor and the shared renderer still draw its graph as before.

### Judge validation, strings and CLI options

**Judge validation and probes (6.2.0).**

- `JudgeValidation.Result` gains `selfPreferenceChecked` and `positionBiased` (the old constructors are kept; a result that did not check self-preference is not usable for gating).
- `Metamorphic.Relation` gains `PARAPHRASE`, `MONOTONICITY` and `NEGATION`.
- `weave metamorphic`, `weave judge validate` and the new `weave probe eviction` gain options as listed in the command reference.
- `Splits.of` reads a held-out tag first.

**Strings (6.2.0). Incompatible for scripts that wrote a doubled backslash.**

- The lexer reads `\"` and `\\` inside a string as a quote and a backslash (any other backslash is kept as written), so a string can no longer end with a single backslash before its closing quote.
- `"C:\\dir"` and `"\\d+"` now hold one backslash where they held two, and `"C:\"` (which used to lex) is an unterminated string.
- **What to do:** write `\\` for each backslash you want, and `\\\\` where you meant two.
- Parse errors may end with ` Hint: …` (the message text before it is unchanged).

**CLI options (6.2.0).**

- `weave test` gains `--classes`, `--no-auto-classes`, `--loot`, `--env-file` and `--no-env-file`.
- Every `weave` command gains `-v` / `-vv`.
- **Behaviour change:** the default log level of `weave run`, `resume`, `tick` and `daemon` is now WARNING.
- `ProjectClasses.use` gains an overload with an `auto` flag; the old signature is unchanged.

### A step that changes things records what it sends (after 6.2.0)

**Behaviour change on resume; the journal gains an entry kind.**

- A `run` of a task whose effect is `CHANGES`, and a `use` of a tool that changes things, write `<step>#effect-args` (kind `effect_args`: the arguments, and for a task the effect key and the idempotency key) before the first try.
- **Behaviour change:** a retried or resumed step, and one an operator retries, sends those recorded arguments, not arguments worked out again. Before, arguments that came out different on resume made a new effect record and a new idempotency key, so an unknown outcome did not stop the step and a finished call could be made again. The audit log gains `task_args_replayed` and `use_args_replayed`.
- A journal written by an earlier version has no such entry. A `run` step then finds its effect record by the step and the task (in the same attempt of the step), so an unknown outcome still stops it and a finished call is reused. Keys and kinds that were there before are unchanged, and an older reader ignores the new key.

### Notebooks: an agent learns from being overruled (after 6.3.0 work, unreleased)

**Additive; one behaviour change for hosts that opt in.**

- **Language:** `notebook { file  max_tokens  reflect_with  shows }` inside an agent. A script without it loads and runs as before. An unknown key, a missing `file`, a file outside the script's folder, a `shows:` field no decision of the agent remembers, and a notebook on an agent that proposes no decision are load errors.
- **Identity:** an agent's identity now covers the notes in its notebook. An agent with no notebook, or an empty one, has the same identity as before, so no existing record starts a new epoch.
- **Ledger:** a `responded` record may carry `because` (the person's answer to "why?"). Older readers ignore it. A run journal gains `<step>#decide-why`, written only when the agent keeps a notebook and the person decided differently.
- **Files:** a notebook is a Markdown file; its versions are `<file>.history/vNNNN.md` with `<file>.history/log.jsonl` (one JSON object a line: `version`, `at`, `kind` of `reflection`, `edit` or `rollback`, `note`, `chars`).
- **New public API:** `io.github.llm4j.loom.notebook.Notebook`, `Meter`, `Reflection`; `LoomHost.notebook(String)`, `LoomHost.reflect(String)`, `LoomHost.Builder.notebooks(Path)`, `LoomHost.Builder.replayPastCases(boolean)`; `HarnessExecutor.setNotebookRoot(Path)`, `notebookRoot()`, `notebookText(AgentDef)`; `AgentIdentity.of(LoomScript, DecisionDef, Path, PromptCatalog, String)`; `AgentDef.NotebookConfig`, `getNotebook()`, `setNotebook(...)`; `LadderEngine.Earned` and the default method `LadderEngine.Inheritance.earned(...)`. `AgentPrompts.Host` gains a default method.
- **Behaviour change (opt-in):** a `LoomHost` built with `replayPastCases(true)` replays a changed agent's recorded cases when its decision says `when the agent changes: test it on past cases`; without it a host starts the agent over, as before.
- **Behaviour change:** the reason recorded with a new epoch under `test it on past cases` now ends with what the replay found (`test it on past cases: replay … over N past cases: …`). Code that compared the reason to the exact text `test it on past cases` should look for it at the start.

### The OpenAPI tool left the core (after 6.2.0)

**Incompatible for Java code that used the old classes; Loom scripts are unaffected.**

- Removed from `ai-agent4j`: `OpenAPITool`, `OpenAPIParser`, `OpenAPISpec`, `OpenAPIEndpoint`, `OpenAPIParameter` and `RequestAuth` in `io.github.llm4j.agent.tools.openapi`, deprecated for removal since 6.2.0, and the `swagger-parser` dependency that only they used.
- **Why:** `swagger-parser` brought 44 of the core's 54 runtime jars (about 19 MB in all), among them Guava, two generations of the Swagger libraries and a Jackson YAML module older than the core's Jackson. The core is now a 1.2 MB jar plus 13 dependency jars (about 9 MB). `CoreWeightTest` pins the core's direct dependencies, so a new one fails the build until it is named.
- **Added to the core's declared dependencies:** `jackson-dataformat-yaml` and `jackson-datatype-jsr310`, at the repository's Jackson version. The core already used them (YAML prompt files, dates in stored JSON) but got them through `swagger-parser`, at 2.15.
- **Migration:** add `io.github.srijithunni7182:ai-agent4j-tools-openapi` and make one tool per operation with `new OpenApiKind().create(name, Map.of("spec", ..., "operation", ...), baseDir)`. Credentials are the `auth_header`, `auth_query` and `auth_value` options; a `CredentialSource` goes in the `lateBound` map. The table is in [OpenAPI Tool](../src/ai-agent4j/wiki/OpenAPI-Tool.md#moving-from-the-old-core-classes). An application that used Guava, Commons IO or Commons Lang without declaring them must declare them now.
- `weave` bundles the module, so `use: openapi` keeps working with no change.
- **Policy note:** the deprecation policy keeps a removal for a major release. This removal lands in the first release after 6.2.0, together with the first Maven Central release of `ai-agent4j-tools-openapi`, so that release should be numbered as a major one or the removal held until after it.

---

## Agents, models and providers

### Batch requests (phase 38a, after 6.2.0)

All additive. A client, provider or embedding provider that does not override the new default behaves as before, and no request it sends changes.

- The new package `io.github.llm4j.batch`: `Batches` (and `Batches.Builder`, `Batches.Fallback`), `BatchItem` (sealed: `ChatItem`, `EmbeddingItem`), `BatchResult` (sealed: `Succeeded`, `Embedded`, `Failed`, `Expired`, `Cancelled`), `BatchError`, `BatchHandle` (its token format `llm4j-batch.1.` is versioned), `BatchProgress`, `BatchCapability`, `BatchKind`, `BatchMode`, `BatchProvider` (for provider authors), `BatchListener`, and the exceptions `BatchNotSupportedException`, `BatchSubmissionException`, `BatchProtocolException` (all `LLMException`s).
- The defaults `LLMClient.batchProvider()`, `LLMProvider.batchProvider()` and `EmbeddingProvider.batchProvider()`, all empty. A wrapper that keeps the default hides the batch API of what it wraps: that is deliberate, so a batch cannot go around a budget or masking that does not know batches.
- `DefaultLLMClient.batchProvider()` exposes its provider's batch API, with the checks it applies to a call (tools, media, and a refusal of grounded requests).

### Batch requests through wrappers (phase 38b, after 6.2.0)

All additive.

- `BatchProvider.prepare(BatchKind, List<BatchItem>)` and its result `BatchProvider.Prepared` (`NOTHING`, `abandon()`); the default does nothing, so a provider written against 38a still compiles and behaves the same.
- The abstract class `ForwardingBatchProvider`, which passes every method of a `BatchProvider` through.
- `PriceTable.batchPrice(String)` and `PriceTable.BATCH_SUFFIX` (`@batch`). A price file whose model ids already contained `@batch` would now read them as batch prices.
- `BudgetSet.charge(Charge)`, which records spend that was never held back.
- `batchProvider()` overridden by `MaskingLLMClient`, `BudgetedLLMClient`, eval4j's `LlmCallCounter` and Loom's `JudgeMeter` and `ServedModelRecorder`: a batch through them, which 38a refused, now reaches the provider's batch API.

### Batch requests: providers, telemetry and audit (phases 38c to 38f, after 6.2.0)

All additive. No provider's batch API is on unless declared, so no request a provider sends changes.

- `BatchLimits` (the documented limits of OpenAI, Anthropic, Gemini and xAI). `OpenAiStyleBatches` and its `LineCodec`, for a provider that speaks OpenAI's batch format.
- `Dialect.withBatch`, `Dialect.Builder.batch(...)` (two overloads), `Dialect.batchCapability()`, `Dialect.batchCapability(String)`, `Dialect.batchFormat()` and the enum `Dialect.BatchFormat`; `ResponsesDialect.withBatch`; `AnthropicProvider.withBatch` and `GoogleProvider.withBatch`, each returning a copy. `batchProvider()` on `OpenAiCompatibleProvider`, `OpenAiResponsesProvider`, `AnthropicProvider` and `GoogleProvider`.
- The new `OpenAiEmbeddingProvider` (`io.github.llm4j.agent.rag.embedding`).
- `HttpClientWrapper.getStream`, `delete` and `postFile`; `StreamingBody.lines(int)`.
- `ModelCallEvent` gains the component `batch` (the record `ModelCallEvent.Batched`), `batched()` and `Builder.batch(mode, provider)`. The two earlier canonical shapes are kept as constructors and give `batch == null`. Code that deconstructs the record by position, or calls the canonical constructor with 20 arguments, is unaffected; a record pattern written against the 20 components no longer matches.
- `ModelStats` gains the component `batched`; the 14-argument shape is kept as a constructor. **Behaviour change:** batched calls are no longer in `ModelStats.latency()` (they never were reported before, as batches had no events).
- `BatchListener.call(ModelCallEvent)` (a default that does nothing) and `Batches.Builder.auditLogger(AuditLogger)`.

### Batch requests: evaluations and checkpoints (phase 38g, after 6.2.0)

- **Changed before release:** `BatchProvider.submit` takes a fourth argument, the caller's tag (`submit(kind, model, part, tag)`). The three-argument form was in 38a, which has not been released; a provider written against it adds the parameter and may ignore it.
- `BatchProvider.find(String)` (a default answering `Lookup.UNKNOWN`) and the sealed `BatchProvider.Lookup` (`Found`, `Absent`, `Unknown`); `ForwardingBatchProvider` forwards it.
- `Batches.submitOnce(items, checkpoint, key)` and `Batches.restart(checkpoint)`; `BatchCheckpoint` (with `Entry` and `file(Path)`) and `BatchStateUnknownException`.
- `LlmClassifier.requests(ClassifyRequest)` and `LlmClassifier.result(request, responses, millis)`; `classify` now runs through them and behaves as before.
- eval4j: `io.github.llm4j.eval.batch.JudgeBatch` (and its `Summary`), `LlmJudgeCondition.evaluateAll` and `LlmJudgeCondition.Judgment`, `ClassifierComparison.Builder.batched`, `EvalRun.recordBatch`. `ClassifierComparison.Report` gains the component `batches`; its six-argument shape is kept as a constructor.
- Loom: `weave eval --batch` and `--batch-restart`. The eval4j run bundle may hold `env.batches`; a reader that does not know it ignores it.

### Batch requests: `batch for each` in Loom (phase 38h, after 6.2.0)

- Loom language: `batch for each <item> in <list> max N [timeout D] [fallback concurrent] { one step }`. `batch` is a word only before `for`, so no script that loaded before changes meaning.
- Loom: `RunJournal.restartBatch(stepId)` (a default method) and the constants `RunJournal.RESTART_BATCH` and `RESTART_BATCH_KIND`; `LLMClientFactory.offline()` (a default answering false); `ForEachStmt.isBatch()`, `getTimeoutMillis()`, `isFallbackConcurrent()` and their setters; the trace events `batch_submitted`, `batch_progress` and `batch_ended`. A run journal may hold entries of kind `batch` (under `<step>/batch`) and `batch_restart`; a reader that does not know them ignores them.
- A failed step's category may be `batch_state_unknown`.
- Core: `io.github.llm4j.provider.BatchCapabilities.of(kind, model)`, what a kind of provider batches by default, read offline.
- Core, a behaviour that changes: `Dialect.XAI` now declares batches (`BatchFormat.REQUESTS`, `BatchLimits.XAI`) for the Grok 4 family, after a recorded batch. A `Batches` over an xAI client on `grok-4…` therefore goes to xAI's batch API where it was refused before (or ran as ordinary calls with the fallback).

### Batch requests: Spring, the editor and weave doctor (phase 38j, after 6.2.0)

- Spring Boot starter: `Llm4jBatchProperties` (`llm4j.batch.enabled`, `fallback`, `concurrency`, `poll-first`, `poll-max`) and `Llm4jBatchAutoConfiguration`, which adds one `Batches` bean over the primary `LLMClient` chain (budgets and masking included) when `llm4j.batch.enabled=true`. Off by default, so an application that does not set it sees no new bean. The properties are a record of their own; `Llm4jProperties` is unchanged.
- Loom: `io.github.llm4j.loom.execution.BatchReadiness` (`of(script)`, `batches(script)`, the `Model` record and the `Support` enum) and `Doctor.batch(models, scriptBatches, prices)`. **Behaviour change:** `weave doctor` prints a `Batch` line for a script that has an extract or intentclassify step; it warns only when the script has a `batch for each` and its `prices.properties` lacks the `model@batch` line of a model that batches natively, which can turn an exit code of 0 into 1. `Doctor.run(Context)` and `Doctor.Context` are unchanged: the command adds the line.
- VS Code: the Evaluate command has a third mode, "Evaluate at batch price" (`weave eval --batch` with the `loom.observe.maxTokens` cap), asked for after a confirmation.

### Batch requests: review fixes (after PR 165, after 6.2.0)

Additive, plus one behaviour change:

- `HttpClientWrapper.withoutRetries()`: a wrapper that shares the HTTP client and sends each request once.
- `BatchSubmissionException.outcomeUnknown()` and the constructor `(String, Throwable, boolean)`; the two-argument constructor keeps its meaning (`false`).
- **Behaviour change:** the four native batch providers send a batch create (and a file upload or request add) once, with no retry on a 429 or 5xx, because a retry after a lost reply could create and bill a second batch. Reads, polls and result downloads still retry.
- `BudgetedLLMClient`'s batch provider releases a batch's reservation on `cancel`.


### Retired OpenAI models (after 6.2.0)

Additive, plus one behaviour change:

- `RetiredModel` (a record: vendor, model, shutdown date, replacement, note, source; `message()`) and `RetiredModels` (`NONE`, `OPENAI`, `find`, `isEmpty`, `builder(vendor, source)` with `shutDown(...)` and `build()`) in `io.github.llm4j.provider.openai`.
- `Vendor.retirement(String)`, `Dialect.retirement(String)`, `ResponsesDialect.retirement(String)`, and `retiredModels(RetiredModels)` on `Dialect.Builder` and `ResponsesDialect.Builder`. `Dialect.toBuilder()` carries the list, so a variant of `Dialect.OPENAI` keeps it.
- **Behaviour change:** `OpenAiCompatibleProvider` and `OpenAiResponsesProvider` on `Dialect.OPENAI` / `ResponsesDialect.OPENAI` at OpenAI's own base URL throw `InvalidRequestException` for a model on `RetiredModels.OPENAI` without sending it (OpenAI answered 404 before). At another base URL the request is sent as before, and a 404 for a retired model becomes an `InvalidRequestException` whose message names the replacement, with the original as its cause.
- **Behaviour change, Loom:** `DefaultLLMClientFactory.problem` reports a retired model, so a script naming one fails `weave check` and loading. Scripted and mock model factories are unaffected.
### Batch requests: the trace, prices, inspect and Fabric (phase 38i, after 6.2.0)

- **Changed before release:** `ModelCallEvent.Batched` gains a third component, `id` (the provider's batch id); the two-argument shape is kept as a constructor and gives `id == null`. `ModelCallEvent.Builder.batch(mode, provider, id)` is new. `Batched` came in 38f, which has not been released.
- Core: `PriceTable.parse(String)`, returning `PriceTable.Parsed` (the table and a list of `PriceTable.Problem`s, each with its line number); `PriceTable.prices()`; `PriceTable.LINE_FORMAT`. `PriceTable.load(Path)` now reads through `parse`.
- **Behaviour change:** `PriceTable.load` refuses a negative price and a model priced twice, naming the file and the line. Before, a negative price was read and the second line of a model silently replaced the first. No price file in this repository has either.
- loom-inspect-core: `PriceBook` reads the core's whole format (search, cache read, cache write and `model@batch` lines) where it refused any line with more than two prices. `PriceBook.Entry` gains the components `search`, `cacheRead` and `cacheWrite` and the method `batch()`; its three-argument shape is kept as a constructor. New: `PriceBook.batchCost`, `hasBatchPrice`, `BATCH_SUFFIX`, `LINE_FORMAT` and `STANDARD_RATE_NOTE`. Its problem messages are now the core's words. The module itself still has no dependency on the core; a test in it reads the same lines with both and requires the same result.
- loom-inspect-core: `Semconv.LLM4J_BATCH_MODE` (`llm4j.batch.mode`), `LLM4J_BATCH_ID` (`llm4j.batch.id`) and `BATCH_NATIVE`. A batched call's span carries them. **Behaviour change:** the run view puts such calls in their own model row, named `<model> (batch)` with `batch` set to the mode, keeps them out of the latency percentiles and the latency-spike incident, and prices a native one at its batch line; a row priced at the standard rate for want of one has `priceNote`.
- Loom trace: `model_call`, `extract_end` and `classify` data may hold `batch_mode`, `batch_provider` and `batch_id`; a reader that does not know them ignores them.
- Fabric: the Configuration page's structured price entries may hold `search`, `cacheRead` and `cacheWrite`, and a batch price is an entry for `model@batch`. Entries without them are read as before.
- The simulator has a `batch-expired` scenario.

### Speech, playback and the policed HTTP layer for your own code

**New**

- `OpenAiTextToSpeechProvider.openai(config)` / `.xai(config)` and `OpenAiTranscriptionProvider.openai(config)` / `.xai(config)` in `io.github.llm4j.provider.openai`: speech and hearing from OpenAI and xAI. See [Speaking and Listening](../src/ai-agent4j/wiki/Speaking-and-Listening.md).
- `ReActAgent.Builder.ttsVoice(String)`: the voice `speak` asks for.
- `HttpClientWrapper.postForBytes(url, json, headers, maxBytes)` and its `Binary` record (in the internal `io.github.llm4j.http` package).
- In `ai-agent4j-tools`: `HttpSupport.forHosts(timeout, maxBytes, hosts...)` and `HttpSupport.get(url, headers)`, the policed HTTP layer in one line for a tool of your own; and `PolicedMcpPoster`, a public `McpHttpPoster` for `McpHttpTransport` (Loom's package-private `HttpMcpPoster` is gone; Loom uses it).

**Behaviour change**

- `ReActAgent.speak` no longer sends `bulbul:v2` when no model is set: the provider chooses (Sarvam's default is `bulbul:v3`). Set `ttsModel("bulbul:v2")` to keep the old voice.
- `ReActAgent.Builder.autoPlayAudio` is **off** by default (it was on). `speak` returns the audio either way; turn it on to also play it on the machine's speakers.
- A `ReActAgent` no longer builds a `JavaAudioPlayer` up front, so building one no longer creates `{java.io.tmpdir}/llm4j-audio-cache`.
- `JavaAudioPlayer` plays from memory and writes nothing to disk (it kept every clip under the session's name, which a session id could steer outside the folder). A format Java Sound cannot play, such as MP3, is skipped with one warning instead of a logged stack trace.
- `TextToSpeechResponse` copies its bytes in and out.
- A remote MCP server in Loom is reached at its own host only, and a reply cut at the 8 MB cap is refused rather than handed on half read.

**Deprecated**

- `JavaAudioPlayer(Path cacheDir)`, for removal: the folder is no longer used. Use `new JavaAudioPlayer()`.

**Unchanged:** the `TextToSpeechProvider`, `SpeechToTextProvider` and `AudioPlayer` interfaces, the request and response types' constructors and accessors, and Sarvam's providers.

### Run controls, streaming and interventions

The agent library's run controls are additive.

- `ReActAgent.run(question)` behaves as before. `run(question, RunHandle)` adds steering, pausing, wrapping up and cancelling.
- `AgentResult` gains `getStop()` (a `StopReport`), `isWrappedUp()` and `isCancelled()`.
- Streaming, reasoning and tool hooks are builder options that are off by default.
- Loom adds the agent settings `streaming`, `reasoning` and `steerable`, the `on_stopped` handler and the `intervention` block. A script that does not use them behaves exactly as before.
- The graph JSON gains an `outcome` node kind, a `stopped` edge label and the optional agent flags `streaming`, `reasoning` and `steerable` (older readers ignore what they do not know).
- The trace gains the events `intervention` and `step_stopped`, and the run journal the entry kinds `steer`, `stop`, `skipped` and `discarded`.
- **Journal versioning:** the journal has no format version, so an older `weave` is not stopped from opening a journal with these entries (the design plans a stamp that would make it refuse; it is not built). Finish a run that has them with the version that wrote them.

### Media in a message (phases 31b and 31c)

Additive, except where marked.

**New in `io.github.llm4j.model` (31b)**

| Type | What it is |
|---|---|
| `MediaKind` | The enum `IMAGE`, `AUDIO`, `VIDEO`, `DOCUMENT` |
| `Media` | Made with `Media.of(kind, bytes, name, policy)` or `Media.image/audio/video/document(path, policy)`. Its type is decided from its bytes; it prints `media:image/png:182340B:ab12cd34`, serialises as a `MediaDescriptor` and is not `Serializable` |
| `MediaDescriptor` | A record |
| `MediaPolicy` | A record: per-item, per-message and per-request limits and a closed allow-list per kind |
| `MediaCapabilities` | What a model takes |

- `Message` gains `getMedia()`, `Message.user(text, media)` and `Builder.media(...)`. Only a user message can carry media. `toBuilder`, `withContent`, `equals` and `hashCode` keep it; the old constructors mean "no media"; JSON writes descriptors, and reading a message back leaves the media empty.
- `LLMRequest` gains `getMediaPolicy()`, `mediaKinds()` and `Builder.mediaPolicy(...)`, and now refuses media over the policy.
- `LLMClient.mediaCapabilities(String)` and `LLMProvider.mediaCapabilities(String)` are default methods returning `NONE`.
- `DefaultLLMClient` refuses a request whose media the model cannot take before any call. The budgeted, masking and routing clients pass the answer on (the router takes the intersection).

**Phase 31c makes it work**

- `Dialect.mediaCapabilities(String)` and `ResponsesDialect.mediaCapabilities(String)`, and the builder methods `Dialect.Builder.mediaModels(MediaKind, Pattern)` and `ResponsesDialect.Builder.mediaModels(...)`, record what a model takes by name.
- `mediaCapabilities(String)` is overridden by the OpenAI-family, Anthropic, Google and Ollama providers.
- `Providers.requireMedia(LLMProvider, LLMRequest)` is the refusal every provider calls first, so media sent straight to a provider that cannot take it is refused and never dropped.

**Incompatible.** A model nobody recorded takes nothing, so **a request that carries media to an unrecorded model is refused**. Text is unchanged.

Wire shapes and the table of what each provider takes: [wiki/Media-Input.md](../src/ai-agent4j/wiki/Media-Input.md).

### Media with agents, masking, budgets and compaction (phase 31d)

Additive, except where marked.

- `ReActAgent.run(String, List<Media>)` and `run(String, List<Media>, RunHandle)` send media with the first user message of a run (native loop) or with the single user message of each call (text loop). `ReActAgent.Builder.mediaPolicy(MediaPolicy)`.
- **Incompatible:** the existing `run(String)` and `run(String, RunHandle)` are unchanged, but **a call that passes a bare `null` as the second argument, `run(question, null)`, is now ambiguous and does not compile**. Write `run(question)` or `run(question, (RunHandle) null)`.
- **Incompatible:** `MaskingLLMClient.allowUnscannedMedia()`. **A `MaskingLLMClient` now refuses a request that carries media** (it cannot mask a picture or a recording) until this is called. Text is unchanged.
- `io.github.llm4j.budget.MediaTokens.estimate(Media)`. `CharsPerTokenEstimator` now adds it to the prompt estimate, so a budget or a context window that was blind to media now counts it. Text-only estimates are unchanged.
- `Messages.DROPPED_MEDIA`, `Messages.droppedMedia(Message)` and `Messages.describeMedia(...)`. The `drop_oldest` marker and the `summarize` summary say which media they removed (text-only output is unchanged).

### Media in Loom (phase 31e)

Additive. A script that does not use the new words is unchanged.

**New syntax**

- A trailing `attach image|audio|video|document "<file>", …` on `delegate`, `broadcast`, `handoff` and `human_prompt`.
- Media inputs in `extract … from`.
- Top-level `media_root: "<folder>"` and `media { max_bytes: … max_items: … }`.
- `media: unscanned` in an agent's `guard { }` and in an `extractor`.
- The words are contextual, so an existing agent, variable or parameter named `attach` or `media` still parses.

**New types and members**

- In `io.github.llm4j.loom.ast`: the records `AttachItem` and `ExtractMedia`; `getAttachments()` on `DelegateStmt`, `BroadcastStmt`, `HandoffStmt` and `HumanPromptStmt`; `ExtractStmt.getMediaInputs()`.
- `LoomScript.getMediaRoot()`, `getMediaMaxBytes()` and `getMediaMaxItems()`; `GuardConfig.isUnscannedMedia()`; `ExtractorDef.isUnscannedMedia()`.
- `AgentDef` carries the `cache` setting. Added in 31a: `cache: true | false` on an agent.
- New audit rule LA23. The journal gains `#media` sibling keys that older readers ignore.

**Incompatible only for:** an agent or extractor with `pii: mask|block` that is sent media now fails unless it says `media: unscanned`.

Guide: [LOOM_GUIDE.md](../src/loom/ai-agent4j-loom/LOOM_GUIDE.md).

### Prompt caching (phase 31a)

**New in `io.github.llm4j.model`**

- The class `PromptCache` (with its builder; at most four breakpoints), and `LLMRequest.getPromptCache()` / `LLMRequest.Builder.promptCache(...)` (kept by `toBuilder`, in `equals`).
- New constants `Providers.CACHED_TOKENS` and `Providers.CACHE_WRITE_TOKENS` (the metadata keys `usage.cached_tokens`, which OpenAI already reported, and `usage.cache_write_tokens`). Anthropic and Google now report them.
- `PriceTable.Price` gains two components, `cacheReadPerMillion` and `cacheWritePerMillion` (null means "priced as input"). Its two- and three-argument constructors are kept, and `PriceTable.load` accepts two more optional fields.
- `BudgetSet.Pricing` gains the default method `cost(prompt, completion, cachedRead, cacheWrite)`.
- `ReActAgent.Builder.promptCaching(boolean)`, on by default.
- Loom: the agent setting `cache: true | false`, `AgentDef.isPromptCaching()`.

**Behaviour change.** A looping agent now sends cache markers to Anthropic. This changes its bill, not its answers.

### Native JSON output (phase 30a)

All additive. Existing clients and providers answer `NONE`, so nothing changes for them.

**New in `io.github.llm4j.model`**

- The record `ResponseFormat` (name, JSON Schema, strict) and the enum `StructuredOutput` (`NONE`, `JSON_SCHEMA`).
- `LLMRequest.getResponseFormat()` and `LLMRequest.Builder.responseFormat(...)` (kept by `toBuilder`, in `equals`).
- `LLMClient.structuredOutput(String model)` and `LLMProvider.structuredOutput(String model)`, both default methods returning `NONE`; a null model means the one the client is configured with.

**Providers and dialects**

- `Dialect.structuredOutput(String)` and `Dialect.Builder.structuredOutputModels(Pattern)`.
- `ResponsesDialect.structuredOutput(String)`, `structuredStyle()`, the enum `ResponsesDialect.StructuredStyle` and `Builder.structuredOutput(Pattern, StructuredStyle)`.
- `AnthropicModels.supportsStructuredOutput(String)`. The Anthropic, Google, Ollama and Responses providers override `structuredOutput`.
- `DefaultLLMClient`, `MaskingLLMClient`, `BudgetedLLMClient` and `RoutingLLMClient` pass the answer on (routing says yes only when every client does).

**In Loom:** the trace event `structured_fallback`, and the keys `structured` and `structured_reason` in the data of `extract_end`.

### Providers and grounding (6.1.0)

All additive. A request without `grounding` produces the same provider requests as before (pinned by `RequestBytesRegressionTest` for Gemini, Claude, Sarvam and Ollama). A script that does not use the new words behaves as before.

**New packages and types**

- `io.github.llm4j.provider.openai`: `OpenAiCompatibleProvider`, `OpenAiResponsesProvider`, `Dialect`, `ResponsesDialect`, `ResponsesGrounding`, `ModelTraits`, `Vendor`.
- `io.github.llm4j.provider.perplexity.PerplexityDecisionsProvider`, `io.github.llm4j.provider.DecisionWire`, `io.github.llm4j.provider.GroundingCapabilities`.
- `io.github.llm4j.grounding`: `Grounding`, `Citation`, `Span`, `SearchUsage`, `GroundingSupport`, `GroundingOption`, `Recency`.

**Existing types only gain members (every previous constructor and shape kept)**

- `LLMRequest.grounding`, `LLMResponse.getCitations()` / `getSearches()` (and `toBuilder()`).
- The `LLMProvider` and `LLMClient` defaults `groundingSupport()` (`NONE`) and `groundingOptions()` (empty).
- `Limits`, `Spent`, `Remaining`, `Charge` and `PriceTable.Price` (a `searches` component and an optional third price number per thousand searches).
- `Dimension.SEARCHES`: a `switch` over `Dimension` that has no default must add the case.
- `ModelCallEvent` / `ModelStats` / `RunStats.totalSearches()`, `ReActAgent.Builder.grounding`, `AgentResult.getCitations()`.
- `GoogleProvider.GROUNDING_OPTIONS` and `AnthropicProvider.GROUNDING_OPTIONS`.
- In eval4j: `hasCitations`, `citesAtLeast`, `citesDomain`, `citesOnlyFrom`, `usedSearches` and `ScriptedClient.sources/searches`.

**In Loom**

- The agent setting `grounding: web { ... }`, the budget field `searches`, the variable `<name>_citations`.
- The provider kinds `openai`, `xai`, `kimi`, `qwen`, `perplexity`, `perplexity_router`, `openai_compatible`, and the options `api`, `header`, `query`.
- Audit rule LA20, the `model_call` / `run_end` trace fields `searches` and `citations`, and the graph agent field `grounding` (the graph schema gains it).

### Model listing, Decisions wiring and paused turns (6.1.0)

All additive. No existing property, type or signature changes.

- `OpenAiCompatibleProvider`, `OpenAiResponsesProvider` and `AnthropicProvider` now implement the existing `DescribableProvider` (`listModels()`, `getFirstAvailableModel()`), with the new `io.github.llm4j.provider.ModelListing` helper and `Dialect.modelsPath()` / `ResponsesDialect.modelsPath()` (plus their builder methods). The default is `/models`; it is null for Perplexity's Orchestrator and Agent API, whose `listModels()` throws `InvalidRequestException`.
- `AnthropicProvider.chat` continues a `pause_turn` reply; a reply that never pauses is sent and read exactly as before.
- Loom gains the provider kind `perplexity_decisions`.
- The Spring starter gains `llm4j.classifiers.<name>` (the `Classifiers` bean), `llm4j.budget.searches` and `llm4j.pricing.models.<m>.search-per-thousand`.

### Sarvam V2

**Additive:** `Dialect.SARVAM`, `Vendor.SARVAM` (kind `sarvam`, prefix `sarvam/`), `OpenAiCompatibleProvider.sarvam(LLMConfig)` and `ModelTraits.sarvam(String)`.

**Behaviour change**

- `Vendor.ofModel("sarvam/…")` now resolves (it returned empty), and `Vendor.kinds()` includes `sarvam`.
- A Loom `sarvam/<model>` or `use: sarvam` and a Spring `provider: sarvam` build an `OpenAiCompatibleProvider` on `/v2/chat/completions` instead of a `SarvamChatProvider` on `/v1/chat/completions`.
- Its provider name is `sarvam` (was `sarvam-chat`) and it calls tools natively.

**Deprecated:** `SarvamChatProvider` (since 6.2.0, kept for at least one minor release per the policy above). Its default model is now `sarvam-105b`, because Sarvam no longer serves `sarvam-m`.

---

## Tools (phase 35)

Newest first. The tools module moved, tool kinds say what they reach, and new kinds and modules were added.

### Integrations (phase 36)

**New**

- **`ai-agent4j-tools-openapi`**, a module whose `OpenApiKind` is the `openapi` tool kind: one declared tool per operation (`operation:`), `base_url`, `server`, `pin`, `max_bytes`, `save_dir`, `save_max_bytes` and the shared network options. `weave` bundles it (Loom depends on it), so `use: openapi` works out of the box.
- **An `mcp` block** takes `args` (a list; each entry one argument), `env`, `env_inherit`, `isolation` (`none`, `process` or `container`, with `image`, `workspace` and `network`), `timeout`, `reach` and `pin`. **`weave mcp list`** (with `--server`, `--write`, `--yes`) starts each server under its declared isolation and lists its tools. `weave check` warns when an `openapi` tool's `pin:` no longer matches the local description.
- **Audit rules** LA31 (extended to an `mcp` server with no isolation or at `none` or `process`), LA34 (an `openapi` tool with no `operation:`) and LA35 (a pin that no longer matches; raised by `weave check`).
- **`credential_rejected`:** `ErrorCategory.CREDENTIAL_REJECTED` and `Outcome.Status.CREDENTIAL_REJECTED` are added at the **end** of their enums, so no existing value moves, and `credential_rejected` joins the categories a workflow test can inject with `fail:`. `Outcome.credentialRejected(String)`, `CredentialRejected` (a `ToolRefusal`) and a tool's outcome `credential_rejected` in the audit trail.
- **`_error_category`:** a new variable inside every `on_failure` block (`credential_rejected` or `other`); a `use` of a tool whose result starts `Error: credential_rejected:` now fails the step (it was bound as a result), so `retry` and `on_failure` apply.
- **Additive members:** `ToolKind.lateBound()` and `ToolKind.create(name, options, lateBound, baseDir, context)` (default methods: a kind that does not list an option as late-bound is unaffected), `McpTransport.onClose` (a default method), `StdioMcpTransport.scrubbed`, `McpClient.restarting`, the exceptions `McpException`, `McpToolException`, `McpTimeoutException` and `McpServerExitedException`, `McpPin`, `NetOptions` (now public), and an `HttpSupport` constructor that takes a trust manager and socket factory (certificate and host-name checks stay on).

- **Remote MCP and the 2026-07-28 revision (36b):** `McpHttpTransport` (Streamable HTTP; a reply as JSON or as server-sent events; `Mcp-Session-Id` in the older era), `McpHttpPoster` (the interface the transport posts through, so a host supplies the guarded HTTP layer), `McpHttpException` and `McpCredentialRejectedException`, `McpTransport.probesModernFirst()` (a default method) and the era negotiation inside `McpClient` (`server/discover`, the version in `_meta` and in the `MCP-Protocol-Version`, `Mcp-Method` and `Mcp-Name` headers, `UnsupportedProtocolVersionError` -32022). A `mcp` block takes `transport: "http"` with `url`, `auth` and `list_auth`.
- **`invoker.NAME` where a credential goes (36b):** `auth_value` of `http` as well as `openapi`, and `auth` of a remote `mcp` block. **`paginate`, `max_pages`, `cursor_path`, `cursor_param` and `page_param`** on `http` and `openapi` (reads only), through the public `io.github.llm4j.tools.Pagination`. `HttpSupport` gains `maxBytes()` and `withLimit(long)` (additive).
- **`command` (36c):** `io.github.llm4j.tools.CommandKind` (public), a typed command line the author wrote, one argument per value, isolation required. `ContainerSandbox.serverCommand(SandboxRequest)` (public, additive) builds the runtime command line for a long-lived server, which `isolation: container` of an `mcp` block (`image`, `workspace`, `network`) uses.
- **`weave connect` (36d):** `openapi`, `mcp`, `command` and `http`, with `--operations`, `--read-only`, `--write`, `--yes`, `--refresh`, `--check`, `--model`, `--budget`, `--repairs` and `--samples`. `OpenApiKind.read(location, baseDir)` (public, additive) reads a description through the guarded layer; `McpDiscovery.discover(def, credentials, baseDir)` (public overload).
- **Tests and capture (36e):** `weave capture` writes what each `use` answered into `tools:`; `weave doctor --network` also connects to the hosts of `http`, `openapi` and remote `mcp` declarations (`io.github.llm4j.loom.doctor.IntegrationHosts`, public).

**Behaviour change**

- **The address a description names is not trusted.** The old tool called whatever `servers` entry the description gave, over any scheme and to any address. The new kind sends every request through `NetPolicy`: unless the declaration names `base_url:`, a loopback, private or link-local address is refused, and plain http needs `allow_http: true`. *Migration:* for an internal API write `base_url:` (the host you name is your own choice), or `allow_private: true` (and `allow_http: true` when it is not https).
- **Requests are guarded and bounded.** A timeout (default 15 s), retries of a read on a 429, a 5xx or a dropped connection (default 2, honouring `Retry-After`; other methods only with `idempotency: true` or `on_unknown: retry`), and a size limit that says it cut. *Migration:* `retries: 0` restores a single attempt.
- **A longer answer is no longer cut at 2,000 characters.** It is shown up to `max_bytes` (default 64 KiB) and says when it was cut; `save_dir:` keeps a long or non-text answer whole. A binary answer with no `save_dir` is refused with a hint, where the old tool returned its bytes as text. An answer that names no content type is returned when its bytes are text.
- **PATCH works** (the old tool listed it and then refused it). Path values are percent-encoded and a value that would climb out of the address (`..`) is refused; the old tool substituted them raw. A header parameter that looks like a credential is not offered to a model.
- **`auth_value` must be at least four characters**, as for every other kind.
- **The description is read by llm4j, not the parser.** A remote description and each external reference are fetched through the guarded layer and pasted in; a reference outside the description's folder, or nested more than twelve deep, is refused.
- **A tool of an `mcp` server is wrapped like any other tool.** `approve: all` and `approve: [tool]` now reach it (they did not), and decisions see its evidence. A tool whose result says `isError` is a failure (it was returned as an answer). A server that cannot list its tools is a load error (it was logged and the agent ran without them); a request that is not answered in 30 seconds is a timeout, a server that exits is restarted twice and then reported, and a call in flight when it exits is not repeated.
- **A server's annotations are no longer used as an effect.** `McpEffects.resolve` used to take `readOnlyHint: true` as `reads` when the annotations had been read; nothing in production ever called it. An undeclared MCP tool changes; `weave mcp list` shows what the annotations suggest. *Migration:* `weave mcp list --write`, or an `effects:` entry per tool.
- **`approve:` may name a tool of an MCP server** that the agent does not list under `tools:`; a name that is neither is a load error when the servers start.
- **The error stream of an `mcp` server** with an `isolation:` line is captured, redacted and bounded instead of inherited; the environment is only what `env:` and `env_inherit:` give. A block with no `isolation:` line behaves as before, with a warning (`weave check`) and LA31.
- **The older all-operations form keeps working** (an `openapi` tool with no `operation:`): the arguments `endpoint`, `method`, `parameters` and `body`, the tool's description, and a per-operation `effects:` map that now reaches the journal. `weave check`'s description of it is shorter: the specification's own text is cut to a short line each. It ends at the next major version, and `weave audit` reports it (LA34).
- **`StdioMcpTransport` no longer logs message bodies** and a server's output that fails to parse is logged by length only.

**Incompatible**

- **A test records an effect only for a tool whose profile says it changes something (36e).** Until now every tool whose kind is journaled recorded its calls as effects in a `weave test` case; now an `openapi` operation declared `effect: reads` (or no effect that changes) records none, so a case that asserted an effect for one fails and should assert nothing. Tools that change (`webhook`, `email`, `shell`, `file` writes, `http` writes, `sandbox`, `command` and the like) are unaffected.
- `Capabilities.operationEffect(ToolDef, String, Capabilities)` (public, Loom) is removed: nothing in production called it. The per-operation effects reach the run through the tool kind.
- A `switch` over `Outcome.Status` or `ErrorCategory` without a default needs a case for the new value.
- The Loom-side kind class `io.github.llm4j.loom.tools.OpenApiKind` is gone (it was package-private).

**Deprecated, then removed:** `OpenAPITool`, `OpenAPIParser`, `OpenAPISpec`, `OpenAPIEndpoint` and `OpenAPIParameter` in `io.github.llm4j.agent.tools.openapi` (deprecated since 6.2.0, `forRemoval = true`; removed with `swagger-parser` from the core after 6.2.0, see [The OpenAPI tool left the core](#the-openapi-tool-left-the-core-after-620)). *Migration for Java users:* add `ai-agent4j-tools-openapi` and build the tool with `new OpenApiKind().create(name, options, baseDir)` (see that module's README); the options are the script's (`spec`, `operation`, `base_url`, `auth_header` and `auth_value`, ...). The old classes keep working until then and are unguarded: they use a bare `HttpClient`, and the parser fetches remote references on its own.

**Unchanged:** every script that loads today still loads. `use: openapi spec: "x.json"` with no other option is the older all-operations tool; an `mcp` block with only `transport`, `cmd` and `effects` runs as before.

---

### The extras modules (phase 35e)

Additive, with one behaviour change in Loom.

- **New artifacts:** `ai-agent4j-tools-search` (`SearchKind`, the `SearchProvider` SPI, `BraveSearch`, `FakeSearch`, `SearchHit`), `ai-agent4j-tools-documents` (`DocumentsKind`, `Extracted`), `ai-agent4j-tools-git` (`GitKind`) and `ai-agent4j-tools-browser` (`BrowserKind`, the `BrowserBackend` contract, `CdpBrowser`, `FakeBrowser`, `RequestGate`).
- In the light module, `SandboxKind.servedPorts(...)` is new.
- **Behaviour change:** at the end of a top-level run Loom closes and drops every tool it built that is `AutoCloseable` under its wrappers. A host kind whose tool implements `AutoCloseable` is now closed after each run and built again for the next.
- The message for a script using `search`, `documents`, `git` or `browser` without its jar names the module.

### `sandbox` and kinds that name each other (phase 35d)

Additive, with one looser option.

- **In `ai-agent4j-tools`:** `SandboxKind`, the `SandboxBackend` SPI with `ProcessSandbox`, `ContainerSandbox` and `FakeSandbox`, the records `SandboxRequest` and `SandboxResult`, and `EgressProxy`; `NetPolicy.servedPort(...)`.
- **In the core**, default methods so existing kinds and contexts compile and behave as before: `EffectContext.lookup(String)` (null), `ToolKind.resolvedPerCall()` (none), `ToolKind.references()` (none) and `ToolKind.buildsAtRunStart()` (false).
- **In Loom:** the same three on Loom's `ToolKind`, and `ToolFactory.declarations(...)` and `buildsAtRunStart(String)`.
- **Behaviour change:** `http`'s `base_url` is no longer required when `reaches:` names a sandbox (it is still required otherwise, with the same message).

### `workspace` and a per-call effect policy (phase 35c)

Additive.

- `WorkspaceKind` in `ai-agent4j-tools` (built in to Loom).
- In the core, `Effectful.policy(Map)` is a default method returning `policy()`, and `EffectTool` asks it for each call. A tool can say that one action (a restore) is safe to repeat after an unknown outcome and another (an append) is not. An existing tool behaves as before.

### New tool kinds and the origin of a tool's result (phase 35b)

Additive, with one stricter behaviour.

- **In `ai-agent4j-tools`:** `ComputeKind`, `VerifyKind` and `ScanKind` (`compute`, `verify`, `scan`, built in to Loom).
- **In the core:** `ToolProfile.pure(String)`, and `ToolKind.uncheckedResult(Map)` (a default method returning none) with the constant `ToolKind.WHOLE_RESULT`.
- **In Loom:** the same default method on Loom's `ToolKind`, `ToolFactory.uncheckedResultOf`, and `Capabilities.written(ToolDef)` is public.
- **Stricter:** a `use` step binds the fields a kind names as unchecked model text, and the result of a kind that reaches nothing and names no fields with the origin of its arguments (it was always "not model-written"). This affects `calculator`, `datetime`, `current_time` and the language kinds given model text, under a declared policy.

### Tool kinds say what they reach (phase 35a)

Additive in the core, two behaviour changes in Loom.

**New**

- Core (`io.github.llm4j.agent.tool`): `ToolProfile` (a record: `untrusted`, `privateData`, `outward`, `effect`, `isolation`, `journaled`, `known`, `note`) and `Isolation` (`NONE`, `PROCESS`, `CONTAINER`, `VM`).
- A default method `ToolKind.profile(Map)` that returns `ToolProfile.unknown(...)`, so an existing kind compiles unchanged and is audited as before an audit knew it: as reaching everything. The six kinds of `ai-agent4j-tools` override it.
- Loom: the same default method on `io.github.llm4j.loom.tools.ToolKind`; `ToolFactory.standardKind(String)` and `standardKindNames()`; `io.github.llm4j.loom.tools.ReachDeclaration`; `Capabilities.profile(ToolDef)` is public.
- `PlanChecker.KINDS` is now the factory's built-in kinds (the same set).

**Behaviour that changes**

1. The rewind checks ask the audit what a tool can change. So `weave check` no longer counts as risky a tool the audit says changes nothing: the language kinds, a `read_only` knowledge graph, a skill registry, a class tool declaring `reach: none`, `reads` or `fetches`, and a tool declaring `effect: none` or `effect: reads`. `side effects: repeat` no longer requires their approval.
2. A tool a host registers under the name `duckduckgo`, `serpapi` or `google_search`, with no declaration, is no longer assumed to be a web search. Like any host tool, the audit assumes it reaches everything unless the `.loot` file declares its reach.

The output of `weave audit` and `weave review` for every script in the repository is otherwise unchanged (`ToolKindCharacterizationTest`).

### Kinds from jars (phase 35a, D3)

- `ToolFactory` finds the kinds a jar lists in `META-INF/services/io.github.llm4j.agent.tool.ToolKind` in the project's class loader (`new ToolFactory()`) or a given one (`new ToolFactory(ClassLoader)`, new).
- New: `ToolFactory.BUILT_IN`, `sources()`, `jarKinds()`, `loadProblems()`, `profileOf(String, Map)`, `knownKind(String)`; `ExecutorValidation.Host.toolKindProblems()` (a default method).
- **Behaviour change:** `ToolFactory.register` (and so `HarnessExecutor.addToolKind`) throws `IllegalArgumentException` for a name already registered, where it replaced the kind. A host that replaced a built-in kind this way must use another name.
- The message for an unknown kind gains how to add an optional module's jar.

### The tools module moved (phase 35a)

The tools module moved to `src/tools/ai-agent4j-tools`. The artifact coordinates are unchanged; its parent is now `ai-agent4j-tools-parent`, which inherits from `llm4j-parent`.

### Tool effects (phase 27a)

All additive. A script that declares no effect behaves as before.

- `ToolDef.getEffect()` (`Optional<TaskEffect>`), `setEffect`, `getOperationEffects()` and `putOperationEffect`.
- `McpServerDef.getToolEffects()` and `putToolEffect`.
- The tool words `effect:` and `effects:`, and the same `effects:` inside an `mcp` block.
- `security.Capabilities` gains `level`, `effectSource` (`Capabilities.EffectSource`: `DECLARED`, `ASSUMED`) and `effectReason` at the end. Its previous six-component constructor is kept and assumes the effect. Also `Capabilities.operationEffect`.
- `security.McpEffects` (new). The review fact model gains `effect`, `effectSource` and `effectReason` on a `tool`.
- **Incompatible (a new load error):** `effect:` together with `reach:` on one tool.

---

## A2A

All additive. Documentation: [docs/a2a](a2a/README.md). The test kit `llm4j-a2a-testkit` is not published.

### A2A, calling (phase 32a)

A new package `io.github.llm4j.a2a` in `ai-agent4j`. Nothing existing changes and no runtime dependency is added.

**Public types**

- The enum `TaskState`; the sealed interface `Part` (`Text`, `Data`, `FileOffered`).
- The records `A2AMessage` (with `Role`), `Artifact`, `RemoteTask`, `SendOptions`, `AgentCardView` (with `Skill`, `Endpoint`, `Extension`, `SignatureStatus`), `ReceivedFile`.
- The sealed interfaces `SendResult`, `ChannelMessage` and `ChannelResponse`.
- The interfaces `A2ATransport` and `AgentChannel`, implemented by the consumer (there is no default transport).
- The final classes `RemoteAgent`, `EndpointGuard`, `ExchangeGuard`, `ChannelContext`, `ReceivedFileSink`, `A2AJsonRpc10` (the only class that knows a wire name) and `A2AException` with its nested subclasses.

### A2A, serving (phase 32b)

Additive. Nothing existing changes. In `io.github.llm4j.a2a`:

- The final class `A2AHandler`; the record `CallerIdentity`.
- The sealed interfaces `A2ARequest` (`Send`, `GetTask`, `ListTasks`, `CancelTask`) and `A2AResponse` (`TaskResponse`, `MessageResponse`, `TaskPage`).
- The interfaces `TaskRunner` (with the record `OwnedTask`), `TaskRunners` and `TaskStore`.
- The final classes `AgentCardBuilder` and `AgentTaskRunner`.
- `A2AJsonRpc10` gained `parseRequest`, `writeResponse`, `writeError`, `writeCard` and the records `Call` and `CardSpec`.
- `A2AException` gained `InvalidParams` and `MethodNotFound`.

### A2A in Loom (phases 32c to 32e)

Additive, with one change to what `weave audit` can report.

**New syntax and commands**

- `remote`, `agent_channel` and `expose` declarations, the `ask` statement, and `delegate` to a remote. The words are contextual: a script that already uses them as names still loads.
- New CLI command `weave card`.

**New public types in `ai-agent4j-loom`**

- `io.github.llm4j.loom.host.LoomTaskRunner` (with the record `ServedEvent`), `RemoteTasks`, `ExposedCard`.
- The AST classes `RemoteDef`, `AgentChannelDef`, `ExposeDef`, `NamedSettings` and `AskStmt`.
- `HarnessExecutor.setA2ATransport`, `setAgentChannel` and `setServedFromOutside`; `TraceEvent.REMOTE` and `EXCHANGE`.

**Changes to existing types**

- `RunSuspended.Reason` gains the constant `REMOTE`: a `switch` over it with no default needs a case.
- `WorkflowGraph` gains the component `exposedAs` and `GraphBuilder.A2AInfo` the component `exposed`; both keep their old constructors.
- The graph JSON gains `exposedAs` on a workflow and the node kinds `remote` and `ask` (the schema allows them).

**Behaviour change**

- `weave audit` gains LA24 to LA27, and the reliability rule LR02 now also fires on a remote call. A script that passed `weave audit --fail-on` may now fail it.
- Loom runs that call a remote need the host to supply an `A2ATransport`. Without one the step fails with a message that says so.

### A2A server half (phase 32 follow-up)

After a check against the A2A compatibility kit. Additive, with one behaviour change.

- `A2AJsonRpc10` gains `idOf(String)` and `requireSupportedVersion(String)`.
- New final class `A2AException.PushNotificationNotSupported` (code -32003).
- **Behaviour change:** `A2AJsonRpc10.parseRequest` now throws `UnsupportedOperation` for `SendStreamingMessage`, `SubscribeToTask` and `GetExtendedAgentCard`, and `PushNotificationNotSupported` for the four push notification configuration methods. Before, it threw `MethodNotFound`. A caller that mapped `MethodNotFound` to its own answer for those names now sees the specification's errors.
- A consumer that serves the handler should call `requireSupportedVersion` with the `A2A-Version` header, which it did not have to before.

---

## Supervision and child workflows (phases 33 and 34)

All additive unless marked. The core (`ai-agent4j`) is unchanged by phase 33.

### Starting and supervising workflows (phase 33)

**New words.** `start`, `wait`, `cancel`, `steer` and `supervise <handle>`, and the top-level settings `max_children` and `max_depth`. They are contextual: a word is a verb only where a statement starts and its shape follows, so no existing script changes meaning.

**New public types**

- In `io.github.llm4j.loom.execution`: `ChildRuns` (where a child keeps its run; a host built on `Persistence` provides one, and an executor given only a journal has none, so `start` fails closed), `ChildScheduler` and `ControlledChildScheduler`, `ChildLimits`, and `SuperviseEvaluator`.
- In `io.github.llm4j.loom.runtime`: `ChildHandle` and `ChildStatus`.
- New methods on `HarnessExecutor`: `setChildRuns`, `setChildScheduler`, `setChildLimits`, `setSuperviseTick` and `tickChildren`. On `LoomHost.Builder`: `childLimits`.

**Changed**

- `RunRecord` gains a component, `parentRunId`; its previous twelve-component constructor is kept.
- The JDBC table `llm4j_loom_runs` gains a nullable column `parent_run_id`, added by `LoomHost.createSchema` to an existing table.
- `weave audit` gains LA28 and LA29.

### Closing the phase 33 gaps (phase 34a)

**New**

- `io.github.llm4j.loom.runtime.Unavailable`: what `wait h -> r` binds for a child that did not complete; reading it raises the status error.
- `io.github.llm4j.loom.execution.ScriptedChild` (with `State` and `Step`) and `ChildScripts`: a test scripts a child instead of running it. `HarnessExecutor.setChildScripts` defaults to none, so every `start` runs its workflow.
- The `children:` key of a `weave test` case is new (`expect.children:` is unchanged).
- `cancel h rewind to <checkpoint> at most N times`, parsed since phase 33, now runs; `weave check` no longer refuses it.
- `ChildHandle.resume()` also clears `wakes`.

**Behaviour change**

- `wait h -> r` on an unfinished child bound nothing (so `{r}` read empty) and now binds a value that raises on read.
- A wait's timeout used a real wait with a frozen clock and now follows the injected clock.
- A `start` reserves its paired judge's budget.
- A handle named in `{...}` text is refused at run time.
- A child folder written by `weave run --journal` gains a `run.json` and is refused by `weave resume` (it is not a run of its own).

**Internal:** `ChildMonitor`, `ChildPairing`, `ChildLimitChecks`, `ChildLauncher.launch` (package-private).

### Declared progress (phase 34b)

**New words.** `progress` (only right after a workflow's `)` and before `{`), `report` (only as `report {` at the start of a statement), and in a `supervise` block `assert progress.<field> changes within <duration>`. Every other use of either word is an ordinary name, so no existing script changes.

**New and changed types**

- In `io.github.llm4j.loom.ast`: `ProgressDecl`, `ReportStmt`; `WorkflowDef.getProgress()`/`setProgress`; `SuperviseStmt.AssertionKind.CHANGES_WITHIN` (a `switch` over the enum needs the new constant).
- `ChildHandle` gains the fact `progress` (a map) and `progressFrom(Supplier)`.
- `SuperviseEvaluator.Facts` gains a component `unchangedMillis`, `ScriptedChild.Step` gains `progress` (old constructors kept in both).
- `graph.Kinds.CHILD_REPORT` (`child_report`) joins `Kinds.ALL` and the graph schema.

**Journal and trace.** A report is an entry `<step>#progress` (kind `progress`, or `progress-dropped`) in the **child's** journal; an older reader ignores keys it does not know. Trace and audit: `progress_dropped`.

### Signals (phase 34c)

**New words.** `notify` (only as `notify <handle|parent> "name"`), `signal` (only as `wait signal "name"`, `wait <handle> signal "name"` and `when signal "name"`) and `parent` (only as the first operand of `notify`). Every other use of each is an ordinary name, so no existing script changes.

**New and changed types**

- In `io.github.llm4j.loom.ast`: `NotifyStmt`, `SignalWaitStmt`; `SuperviseStmt.SignalRule` and `getSignals()`.
- `RunSuspended.Reason.SIGNAL` and `RunSuspended.signal(...)`: a `switch` over the enum needs the constant. Only a child run throws it, so a host that resumes top-level runs never sees one.
- `ChildHandle.pauseOnSignal`, `waitsFor()`, `waitsDeadlineMillis()` and the fact `waits`; `Unavailable.noSignal`.
- `ChildScheduler.idle(long)` (a default method) and `ControlledChildScheduler.onIdle`.
- `ScriptedChild.Signal` and a new `Step` component (the old constructors are kept).
- `HarnessExecutor.simulateSignalFromChild` and `clockMillis` (test seams).
- `graph.Kinds.CHILD_NOTIFY` (`child_notify`) and `CHILD_SIGNAL_WAIT` (`child_signal_wait`), added to the graph schema.

**Journal.** An older reader ignores keys it does not know.

| Where | Entry |
|---|---|
| The **child's** journal | `#sig.in.<name>.<n>` and `#sig.out.<name>.<n>` (kind `signal`), `#sig.take.<dir>.<name>.<n>` (kind `signal-take`), `<step>#deadline` |
| The reader's journal | Kind `signal-wait` at the step, and `notify` at the sender's step |

**`weave test`:** `signals:` and `expect.signals` are new, and a scripted child's step takes `signal:`.

**Audit.** LA30 (see `docs/security/weave-audit.md`): medium when the text reaches a prompt or a task argument (directly or through `set` copies), info otherwise. So `weave audit --fail-on medium` can now fail a script that reads a signal into a prompt. Audit events: `signal_sent`, `signal_received`, `signal_timeout`.

### `wait any` (phase 34d)

- New Loom word `any`, only directly after `wait`, with a handle after it and not a `timeout`. A handle called `any` is still waited for as any handle.
- `WaitStmt.isAny()` and `setAny`; `graph.Kinds.CHILD_WAIT_ANY` (`child_wait_any`), added to the graph schema.
- Journal, in the parent's journal: kind `wait-any` at the step (the event, the child it concerns, the messages it took, and an ordinal `n`).
- `weave test`: `expect.events`.

### Seeing signals and progress (phase 34e)

No public signature changed. A client that ignores unknown fields is unaffected.

- `TraceEvent.SIGNAL` and `TraceEvent.PROGRESS` are string constants (`"signal"`, `"progress"`), and the trace listener sees them.
- `signal` carries the operation (`sent` or `read`), the peer run id, the name and whether it is sticky, **never the text**. `progress` carries `f.<field>` values.
- In `loom-inspect-core`: `Semconv.EV_SIGNAL` (`loom.signal`) and `EV_PROGRESS` (`loom.progress`) are new log events. `RunState` counts signals each way and keeps a child's latest progress. The children listing of a run gains `signals` (`toChild`, `toParent`) and a `progress` entry in a child's summary.

---

## Evaluation and review

### Steps and evidence in eval4j (phase 35f)

Additive.

- `EvalScenario` gains a last component, `steps` (`List<EvalStep>`, null or empty for a case of one step), with `stepList()`. Its earlier canonical constructor (twenty-two components) is kept, as are the older ones, so existing code compiles unchanged.
- New: `EvalStep`, `criteria.Evidence`, `Criteria.evidencePassed` and `Criteria.evidenceAtMost`.
- The run bundle's `run.json` summary gains `costPerPass` (only when the run cost something) and keeps `schemaVersion: 1`, since every change to it is an added field.
- In Loom, `weave eval --json` gains `costPerPass` and `eval.CostPerPass` is new.
- A dataset check now accepts a case with `steps:` and no input of its own, and names a step that has none.

### Judges, datasets and the evaluation lens (phases 28a to 28e)

Newest first.

**Phase 28e: judge choice**

- `JudgeChoice`, `eval.properties` (`judge`), `judge:` in `dataset.yaml`, `--judge same`; review rules LR12 and LR14.
- **Behaviour change:** the default judge of `weave eval` is a different model than the one judged (it was the same model).
- `EvalCommand.judgeLine` changed shape (package-private).

**Phase 28d: only what changed**

- `weave eval --changed`, `--since`; `NodeFingerprints`, `NodeCaseRunner`; `EvaluatorDef.getFalseAlarmLimit`; the `false_alarm_limit` evaluator setting; `eval/last-run-fingerprints.json`, `eval/baseline-fingerprints.json`; the CI file `weave init` writes.
- `EvalSections` titles its section "By agent and node" (it was "By agent"). JSON consumers read the section by its id, `by-agent`, which is unchanged.
- `ScenarioResult.kind` may now be `extractor` or `evaluator`.
- Older runs without fingerprints are read as "no reference".

**Phase 28c: requirements.** `weave eval --requirements`, `--format`, `--approve`; `RequirementsPage`, `RequirementsApprovals`; `eval/requirements-approvals.yaml`. New options and a new file; nothing existing changes.

**Phase 28b: node cases**

- `NodeCasesGate`, `GoldenDatasets.nodeFiles`, `EvalDataset.load(dir, skip)` and `LoomLoader.setGateNoticeWanted`.
- `weave check` reports `NodeCasesGate.problems` as errors.
- `EvalDataset.load(Path)` is unchanged; the new overload leaves out files that hold another kind of case. Loading never reads `eval/golden`.

**Phase 28a: testability lens**

- **Behaviour change:** the testability lens is on by default (`Lens.TESTABILITY.optional()` is now `false`). LT06 no longer needs heuristics, is one finding per script, and its severity follows LT01.
- `DeployOptions` gains a component, `evaluationNotice` (the ten-argument constructor is kept).
- `HarnessExecutor.setEvaluated(boolean)` and the `evaluated` attribute of the run start event (`loom.run.evaluated`, present only when false) are new.
- `GoldenDatasets` (in `io.github.llm4j.loom.eval`) is the shared lookup of which agents and nodes have golden cases.

### Review setup findings and cost fields

Additive.

- `ReviewReport` gains a `setup` component (findings about the machine, such as a key that is not set). Its previous constructors are kept and give it no setup findings, and `withSetupAsFindings()` merges them back.
- The JSON report gains `setup` and `summary.setup`, and each cost workflow `tokenCap` and `capStopsBeforeWorstCase`.
- `weave review` gains `--include-setup`. **Behaviour change:** the default now excludes setup findings from `--fail-on`.
- `weave observe rules` gains `--init`.

---

## CLI and files

New commands, files and options, and one change to how text is substituted.

**Behaviour that changes**

- **Only `{name}` is replaced in a text.** A plain word that is also a variable's name is no longer replaced; a bare variable written where a text goes still means its value. A `substitution:` line is a load error. Review rule LP07 is retired.

**New**

| Item | Notes |
|---|---|
| `real:` | A new key of a workflow test case. Test files without it behave as before |
| `weave fabric up \| down \| status` | A new command. The deployer scripts keep working without it; with it, `fabric-up` generates a first-start admin password instead of refusing, and `run-observed` gains `--secrets-key-file` |
| eval4j `EvalScenario` | Gains six components (`correctConclusion`, `acceptedEquivalents`, `rejected`, `acceptableActions`, `unacceptableActions`, `requiredCitations`). The sixteen-component constructor and every older one are kept, and datasets without them read as before |
| `weave judge validate` | A new command; `eval/judge-validation.json`, a new file |
| `WeaveCLI.run(String...)` | A new public method: runs `weave` in the process and returns the exit code (`main` now calls it) |
| `weave next --format json` (phase 37) | Eleven stages instead of ten: `design-harness` is the second, so the numbers of the later stages move up by one (read stages by `id`). Each stage gains `why`, `see`, `decision`, `missing` and `evidence`, a skipped one `skip`, and the answer `warnings`. Added fields only; the old fields keep their meaning |
| `weave next --skip <stage> --because <reason>`, `--unskip <stage>`; `.loom/skipped.json` | New options and a new file. The README line `Evaluation: skipped` still means stages 2, 3 and 9 of the old numbering (`design-evaluation`, `golden-dataset`, `real-evaluation`) |
| `weave guide-context`, `weave guide-facts`, `weave guide-mcp`; `.loom/guide/` | New commands (the Loom Guide's summary, facts and MCP server) and a new folder of the Guide's events, learner record and editor mailbox |
| VS Code extension 1.11.0 | Needs VS Code 1.101 or newer (was 1.85) |
| `weave security generate`, `--route-danger`, `--emit-test`, `weave gate --protocol`, `weave judge validate --system-model`, and the `expect.told` key of test cases | New |
