/**
 * Loom Language Server — `src/lsp/server.ts`
 *
 * Implements a full LSP server for `.loom` files using
 * `vscode-languageserver/node` and `vscode-languageserver-textdocument`.
 *
 * Tasks covered:
 *   4.1 — Server setup and capabilities
 *   4.2 — Diagnostics with 300 ms debounce (LexErrors + ParseErrors)
 *   4.3 — Undefined agent reference detection (Warning diagnostics)
 *   4.4 — Hover (keywords + defined agents/workflows)
 *   4.5 — Go-to-definition (agent / workflow definitions)
 *   4.6 — Completion (keywords + document-defined agents/workflows)
 *
 * Requirements: 2.1, 2.2, 3.1, 3.2, 3.3, 3.4, 3.5, 4.1, 4.2, 4.3,
 *               5.1, 5.2, 5.3, 5.4, 21.1, 21.2, 21.3
 */

import { contextualDoc } from './contextualWords';
import { ladderCompletions } from './ladderCompletion';
import { stopCompletions } from './stopCompletion';
import {
    createConnection,
    ProposedFeatures,
    TextDocumentSyncKind,
    InitializeResult,
    Diagnostic,
    DiagnosticSeverity,
    Hover,
    Location,
    CompletionItem,
    CompletionItemKind,
    TextDocumentPositionParams,
    MarkupKind,
    Range,
    Position,
} from 'vscode-languageserver/node';

import {
    TextDocument,
} from 'vscode-languageserver-textdocument';

import {
    TextDocuments,
} from 'vscode-languageserver/node';

import { parseDocument } from './parseDocument';

// ─────────────────────────────────────────────────────────────────────────────
// Task 4.1 — Server setup and capabilities
// ─────────────────────────────────────────────────────────────────────────────

/** IPC connection to the VS Code extension host. */
const connection = createConnection(ProposedFeatures.all);

/** Manages open text documents and keeps them in sync. */
const documents: TextDocuments<TextDocument> = new TextDocuments(TextDocument);

connection.onInitialize((): InitializeResult => {
    return {
        capabilities: {
            textDocumentSync: TextDocumentSyncKind.Incremental,
            hoverProvider: true,
            definitionProvider: true,
            completionProvider: {
                resolveProvider: false,
                triggerCharacters: [' ', '.', ':', '('],
            },
        },
    };
});

// ─────────────────────────────────────────────────────────────────────────────
// Loom keyword catalogue
// ─────────────────────────────────────────────────────────────────────────────

/**
 * All Loom DSL keywords with their markdown hover documentation.
 * Requirements 5.1, 5.4
 */
const LOOM_KEYWORDS: Record<string, string> = {
    agent:
        '**agent** `<Name>`\n\nDefines a named AI agent with a model, optional system prompt, tools, skills, persona, and routing policy.',
    workflow:
        '**workflow** `<Name>([params])`\n\nDefines a named workflow that can be executed or called as a sub-workflow.',
    delegate:
        '**delegate** `"<payload>" -> <Agent> -> <output_var>`\n\nSends a prompt to the specified agent and stores the response in `output_var`.',
    handoff:
        '**handoff** `"<payload>" -> <Agent>`\n\nTransfers control to the specified agent, terminating the current execution branch.',
    broadcast:
        '**broadcast** `"<payload>" -> <output_var>`\n\nSends a prompt to all agents in the script and stores each response.',
    parallel:
        '**parallel** `{ ... }`\n\nExecutes all contained statements concurrently and waits for all branches to complete.',
    loop:
        '**loop** `until <condition> [max N] { ... } [on_exhausted { ... }]`\n\nRepeats the body until the condition evaluates to true. With `max N`, stops after N rounds and runs `on_exhausted`. `{_loopRound}` is the current round.',
    batch:
        '**batch for each** `<item> in <list> max N [timeout 24h] [fallback concurrent] { one step }`\n\nSends one `extract` or chat `intentclassify` per item as one provider batch, at about half the price; the answers may take hours. The body is exactly one such step storing into `results[key]`, and `max` is required. Without `fallback concurrent`, a model whose provider cannot batch is refused when the script loads. The batch is journaled, so a resumed run never pays for it twice.',
    for:
        '**for each** `<item> in <list> [max N] { ... } [on_too_many { ... }]`\n\nRuns the block once per list item; `{item.field}` and `{_index}` are visible inside. Prefix with `parallel` to run all items at once. `max N` bounds a list a model wrote: a longer list fails the run before any item starts (or runs `on_too_many`, with `_count` and `_max` in scope).',
    false_alarm_limit:
        '**false_alarm_limit** `<share>`\n\nOn an `evaluator`: the share of clean and near-miss cases it may flag before `weave eval` fails (default `10%`).',
    each:
        '**for each** `<item> in <list> { ... }`\n\nRuns the block once per list item; `{item.field}` and `{_index}` are visible inside.',
    max:
        '**max** `<N>`\n\nUpper bound on the rounds of a `loop until`.',
    on_exhausted:
        '**on_exhausted** `{ ... }`\n\nRuns when a bounded loop reaches `max` rounds without its condition becoming true. `{_loopRounds}` holds the rounds run.',
    expecting:
        '**expecting** `{ field: type, ... }`\n\nOverrides the agent\'s `output_schema` for this one `delegate`.',
    backoff:
        '**backoff** `<duration>`\n\nWait between retries (e.g. `2s`), doubling each attempt.',
    timeout:
        '**timeout** `<duration>`\n\nGives up on a delegate attempt that runs longer than this (e.g. `90s`); counts as a failed attempt.',
    remote:
        '**remote** `<Name> { card: "https://…/agent-card.json"  auth: secret.NAME  agent_channel: <Channel>  timeout: 2h  require_signed_card: true }`\n\nTop level: an agent reached over A2A. Use its name as the target of a `delegate`. The card must be on an https address and stay on that host; the key is bound to it. What comes back is **not trusted**.',
    agent_channel:
        '**agent_channel** `<Name> { audience: staff|caller|automatic  max_questions: N  timeout: 1h }`\n\nTop level: who answers when a remote agent asks a question or needs authorization, and how many questions it may ask. Name it in a `remote`\'s `agent_channel:` or use it with `ask`.',
    ask:
        '**ask** `<Channel> "<question>" -> <var> [expecting { … }]`\n\nAsks the people behind an agent channel a question and keeps the answer; with `expecting`, the reply is checked against the shape. What comes back is **not trusted**.',
    card:
        '**card** `: "https://host/.well-known/agent-card.json"`\n\nIn a `remote`: where its agent card is. https only; the card must stay on this host.',
    auth:
        '**auth** `: secret.NAME`\n\nIn a `remote`: the secret that opens it, resolved per request for that host only. In a remote `mcp` block (`transport: "http"`): the bearer token, `env.NAME`, `secret.NAME` or `invoker.NAME` (the caller\'s, asked for on every request). A literal key is a load error.',
    require_signed_card:
        '**require_signed_card** `: true|false`\n\nIn a `remote`: refuse a card that is not signed. llm4j does not verify the signature itself; with `true`, an unsigned card is refused.',
    audience:
        '**audience** `: staff | caller | automatic`\n\nIn an `agent_channel`: who answers a remote agent\'s questions.',
    max_questions:
        '**max_questions** `: N`\n\nIn an `agent_channel`: the most questions a remote may ask in one exchange, retries included.',
    expose:
        '**expose** `<Name> { workflow: W  description: "…"  agent_channel: <Channel>  text_input: param  max_input: 64k }`\n\nTop level: lets other agents call a workflow over A2A. Text binds only to `text_input`, JSON by parameter name, files are refused. The caller sees a failure as one fixed sentence. `weave card` prints the card outsiders see.',
    text_input:
        '**text_input** `: <parameter>`\n\nIn an `expose`: the one parameter that receives a text message. Always written, even for a workflow with one parameter.',
    max_input:
        '**max_input** `: 64k`\n\nIn an `expose`: the largest message accepted (default 64 KB); a bigger one is refused before any work starts.',
    budget:
        '**budget** `{ tokens: N  calls: N  cost: "$X"  warn_at: 80% }` or `budget N tokens`\n\nCaps what LLM calls may spend: at top level for the whole run, inside an agent (with `per_call`), or after a `delegate`, `broadcast`, `loop until` or `for each`. A call that can\'t be paid for is refused before it reaches the model and is never retried; `{_budget.remaining}` and friends are live.',
    per_call:
        '**per_call** `: N`\n\nInside an agent\'s `budget { }`: caps the output tokens of every answer that agent gives.',
    warn_at:
        '**warn_at** `: 80%`\n\nInside a `budget { }`: when to log a `budget_warning` (default 80%).',
    use:
        '**use** `: webhook | email | http | file | shell | sql | compute | verify | scan | feed | workspace | sandbox | command | serpapi | duckduckgo | google_search | openapi | calculator | datetime | current_time | class`\n\nIn a `tool Name { }` block: the kind of tool. `webhook` posts to Slack, Discord or Teams; `email` sends over SMTP; `http` calls a REST API; `file` reads and writes text files in one directory; `shell` runs named programs; `sql` runs read-only queries; `compute` does exact arithmetic, dates, JSON and CSV; `verify` turns a test report or a schema check into counts; `scan` finds secrets and personal data; `workspace` edits a directory with patches, snapshots and restores; `sandbox` runs allow-listed programs on a workspace in a declared isolation; `command` runs one command line you wrote, with typed holes (`param.NAME`) the model fills, one argument per value. `openapi` is one operation of an OpenAPI description (`operation:`, `effect:`, `pin:`); `weave connect` writes it. With their jars: `search`, `documents`, `git`, `browser`. Secret options (`url`, `password`, `api_key`, `auth_value`, and credential headers) must be `env.NAME` or `secret.NAME`; `auth_value` of `openapi` and `http` (and `auth` of a remote `mcp` block) can also be `invoker.NAME`, a credential of the person running the workflow.',
    isolation:
        '**isolation** `: container | process | vm`\n\nIn a `sandbox`, `command` and `git` tool, and (`none | process | container`) in an `mcp` block: required, with no default. `container` runs the program in Docker or Podman with the workspace as its only mount; `process` is a child process of the run and is not isolation (`weave audit` LA31). A level the machine cannot give is refused; `container` never falls back.',
    protect:
        '**protect** `: "tests/**"`\n\nIn a `workspace` tool: paths that stay read only, so an agent cannot edit what judges its work. A sandbox on the workspace mounts them read only.',
    reaches:
        '**reaches** `: <Sandbox>`\n\nIn an `http` or `browser` tool: the sandbox whose served program it calls, on 127.0.0.1 and that one port, only while it runs (`weave audit` LA32).',
    network:
        '**network** `: none | allow | open`\n\nIn a `sandbox` tool: `none` (default) gives the program no network; `allow` reaches the `hosts:` listed through an egress proxy; `open` reaches any host (`weave audit` LA33). `isolation: process` needs `open`.',
    operation:
        '**operation** `: "getPetById"`\n\nIn an `openapi` tool: the `operationId` of the one operation this tool calls. Without it the tool exposes the whole API (`weave audit` LA34). `weave connect openapi` writes one tool per operation.',
    pin:
        '**pin** `: "sha256-0123456789abcdef"`\n\nIn an `openapi` tool or an `mcp` block: a hash of the operation\'s signature or of the server\'s tool list, written by `weave connect` and `weave mcp list --write`. `weave check` warns when a local description no longer matches (LA35); `weave connect ... --refresh --check` reads the live one.',
    paginate:
        '**paginate** `: link | cursor | page`\n\nIn an `http` or `openapi` tool: follow the pages of a read for the agent, up to `max_pages` (default 10) and `max_bytes`. `cursor` needs `cursor_path` and `cursor_param`; `page` needs `page_param`. Refused for a call that changes something.',
    list_auth:
        '**list_auth** `: env.NAME`\n\nIn a remote `mcp` block whose `auth:` is `invoker.NAME`: a credential used only to list the server\'s tools when the engine starts, before anyone is running the workflow.',
    ok_exit:
        '**ok_exit** `: "0,1"`\n\nIn a `command` tool: exit codes that are not a failure (default: only 0).',
    image:
        '**image** `: "python:3.12-slim"`\n\nIn a `sandbox`, `command` or `mcp` tool with `isolation: container`: the image the program runs in. Pulled only with `pull: true`.',
    serve_port:
        '**serve_port** `: 8000`\n\nIn a `sandbox` tool: the port a served program listens on; enables the `serve`, `stop` and `status` actions. The program is stopped at its deadline, on `stop`, and after a crash when the next run starts.',
    checkpoint:
        '**checkpoint** `Name [starting with name = "value", ...]`\n\nNames a point in a workflow that a later `rewind` can go back to. `start` is the point before the first statement.',
    start:
        '**start** `Workflow(arg = value) [timeout 20m] budget { tokens: N } -> handle`\n\nStarts a workflow as a child run of its own and goes on at once; `handle` (a variable, or `work[key]`) refers to the child. The budget is required and a child\'s spending counts against this run too. A handle is opaque: never write it into text or give it to a task. See `wait`, `cancel`, `steer`, `supervise`.',
    wait:
        '**wait** `handle timeout 5m -> result` or `wait all handles timeout 25m -> results`\n\nParks until the child (or every child of a keyed variable) settles or the timeout passes, then returns either way. The timeout is required. Read `handle.status`, `handle is ok`; `handle.result` only after that check.',
    cancel:
        '**cancel** `handle [use partial | skip | discard | conclude] [reason "..."]`\n\nStops a started workflow. An effect under way finishes and is journaled first; the child stops at its next step. `use partial` keeps what it had as `handle.partial`.',
    steer:
        '**steer** `handle Agent "text"`\n\nTells a `steerable` agent of a started workflow what to do next. The text is literal: a placeholder is a load error.',
    sleep:
        '**sleep** `30s | 5m | 2h | 1d`\n\nWaits a fixed time, then carries on. With a run journal the run pauses (no thread is held) and wakes at the recorded time; without one it waits in place. It costs no tokens and is not counted against `max_resumes`.',
    rewind:
        '**rewind** `to Name [when (condition)] at most N times [carrying name = "value"] [side effects: ask first | keep | repeat] [if it still fails { ... }] [if blocked { ... }]`\n\nGoes back to a checkpoint and runs what came after it again, as a new attempt that keeps the old one as history. A model call runs again; an identical side effect or an identical answer from a person is not repeated.',
    decision:
        '**decision** `Name { proposed by: Agent  choices: a, b, escalate  group cases by: v  remember: x, y  dangerous mistake: propose a, person decides b  ask: who  keep records for: 180 days  when the agent changes: start over | test it on past cases | keep the trust  trust { ... } }`\n\nEarned autonomy: an agent proposes, a person decides, and a ledger of both decides how much freedom the agent has (`watch`, `suggest`, `act`). See `weave autonomy` and `weave replay`.',
    decide:
        '**decide** `Name -> verdict`\n\nOne case of a decision. Binds `verdict` (what takes effect), `verdict_proposal` (the agent\'s choice) and `verdict_level` (watch, suggest or act). At `watch` the person decides without seeing the proposal, so the agent\'s agreement is measured honestly.',
    ladder:
        '**ladder** `Name { rung watch { mode: blind }  rung suggest { mode: confirm  climb when <condition> }  rung act { mode: autonomous  climb when <condition>  slip to suggest when <condition>  sample 5% blind  escalate when <condition> }  climbing needs approval from: someone }`\n\nA named, reusable policy for earning autonomy. Each rung has a mode (`blind`, `confirm` or `autonomous`), a condition to climb into it and a condition to slip out of it. Conditions are expressions over `history`: `history.last(50).count(dangerous) >= 2`. Bind it with `ladder: Name` in a `decision`. See `weave ladder describe`.',
    rung:
        '**rung** `name { mode: blind | confirm | autonomous  climb when <condition>  slip [to rung] when <condition>  sample 5% blind  escalate when <condition> }`\n\nOne step of a `ladder`. `blind`: a person answers without seeing the proposal. `confirm`: a person sees it and accepts, edits or rejects it. `autonomous`: the proposal takes effect without asking.',
    measure:
        '**measure** `name(c) = <expression>`\n\nA pure function of one case, defined by you: `measure edit_size(c) = distance(c.proposal.value, c.response.final)`. Use it in a ladder by name: `history.median(edit_size) <= 10%`. `import "loom/autonomy"` brings the standard ones (`accepted`, `edited`, `rejected`, `agrees`, `edit_size`, `untouched`, `reversed`).',
    climb:
        '**climb when** `<condition>`\n\nIn a `rung`: the condition to move up into it. Missing data is never enough: a condition over no cases is false.',
    slip:
        '**slip** `[to rung] when <condition>`\n\nIn a `rung`: the condition to move down out of it, at once, to the rung below or the one named. A comma between conditions means `or`.',
    sample:
        '**sample** `5% blind`\n\nIn an `autonomous` rung: the share of cases sent to a person who does not see the proposal, chosen by the case id so a resume makes the same choice.',
    escalate:
        '**escalate when** `<condition>`\n\nIn a `rung`: cases that must go to a person whatever the rung, such as `case.amount > 200`.',
    climbing:
        '**climbing** `needs approval from NAME` | `is automatic`\n\nIn a `ladder`: who signs off a move up.',
    ceiling:
        '**ceiling** `: rung`\n\nIn a `decision`: the highest rung of its ladder it may reach, however good the record is.',
    proposes:
        '**proposes** `: post`\n\nIn a `decision`, instead of `choices`: the agent proposes an artifact (a script, a post). A person accepts, edits or rejects it, and how far they moved it is recorded.',
    history:
        '**history** `.last(50).where(careful).rate(agrees).lower95`\n\nIn a ladder condition: the answered cases of this decision and scope in the current epoch. Collections have `where`, `last`, `since`, `by`, `count`, `rate`, `mean`, `median`, `min`, `max`, `sum`, `any`, `all`.',
    trust:
        '**trust** `{ start at watch  never go above suggest  to suggest: after 100 cases over 14 days, agreeing at least 90%  to act: after 300 cases over 30 days, agreeing at least 97%, with no dangerous mistakes  judge on the latest 300 cases  check 5% of cases with a person who doesn\'t see the proposal  always ask a person when amount > 200  drop to suggest when 2 dangerous mistakes in 50 cases  moving up needs approval from: someone }`\n\nInside a `decision`: the rules for earning and losing freedom. Agreement is judged by the lower end of its 95% Wilson interval, over blind cases only. Reaching `act` is a sentence the script has to write (`never go above act`).',
    on_unknown:
        '**on_unknown** `: skip | retry`\n\nIn a `webhook`, `email`, `http`, `file` or `shell` tool: what to do after a crash when it is not known whether an earlier call happened. `skip` (default) does not repeat it.',
    idempotency:
        '**idempotency** `: true`\n\nIn a `webhook` or `http` tool: send an `Idempotency-Key` header, the same one on every attempt of a call, so a receiver that supports it removes duplicates.',
    allow_to:
        '**allow_to** `: "*@example.com, boss@partner.org"`\n\nIn an `email` tool: the addresses the agent may choose. Use `to:` instead for a fixed recipient list.',
    allow_paths:
        '**allow_paths** `: "/repos/*, /search/**"`\n\nIn an `http` tool: the paths below `base_url` the agent may call (`*` within a segment, `**` across).',
    allow_private:
        '**allow_private** `: true`\n\nIn a `webhook` or `http` tool: allow addresses on a private network. Off by default, which also blocks cloud metadata addresses.',
    allow_interpreters:
        '**allow_interpreters** `: true`\n\nIn a `shell` tool: allow shells and interpreters in `allow:`. Off by default, because allowing one allows any program.',
    unattended:
        '**unattended** `: true`\n\nIn a `shell` tool: acknowledges that no person approves its calls. Otherwise an agent must list the tool under `approve:`.',
    env_pass:
        '**env_pass** `: "LANG, TZ"`\n\nIn a `shell` tool: environment variables to pass to the program. Otherwise it gets only `PATH`, `LANG` and `TZ`.',
    outbox:
        '**outbox** `: "outbox"`\n\nIn an `email` tool: write each message to this directory as an `.eml` file instead of sending it. For development.',
    approve:
        '**approve** `: [Tool, …] | all`\n\nOn an agent: those tool calls wait for a person\'s yes. Journaled per call; a durable run pauses until someone answers.',
    max_iterations:
        '**max_iterations** `: N`\n\nOn an agent: the most reasoning steps it may take for one task.',
    cache:
        '**cache** `: true | false`\n\nOn an agent: lets the provider cache the system prompt, tools and conversation a looping agent resends (on by default). Turn it off for an agent that answers in one call.',
    attach:
        '**attach** `image|audio|video|document "<file>", …`\n\nOn `delegate`, `broadcast`, `handoff` and `human_prompt`, before `->`: sends the files with the task. Files are read from the folder named by `media_root`. For `extract`, the file is an input of `from` instead.',
    media_root:
        '**media_root** `: "./assets"`\n\nTop level: the one folder, relative to the script, that `attach` may read from. With none, no file can be attached.',
    media:
        '**media** `{ max_bytes: 20MB  max_items: 4 }`\n\nTop level: caps one attached file and the number of files on one message. In a `guard { }` or an `extractor`, `media: unscanned` lets an agent with a PII guard receive files the guard cannot scan.',
    source:
        '**source** `: "docs/"`\n\nIn a `knowledge` block: a file or directory of md, txt, html, json or csv files.',
    provider:
        '**provider** `Name { use: gemini | anthropic | ollama | sarvam | openai | xai | kimi | qwen | perplexity | openai_compatible  base_url: "…"  api_key: env.X }`\n\nA model endpoint with its own key. Agents use it as `model: "Name/<model>"`. `openai_compatible` needs `base_url` and takes `header:` and `query:`; `openai` takes `api: responses`.',
    persona:
        '**persona** `Name { role: "…" expertise: "…" tone: "…" constraints: ["…"] }`\n\nA persona for agents (`persona: Name`); an agent\'s `system:` prompt follows it.',
    memory:
        '**memory** `{ conversation: "chats"  session: "{user}"  facts: "facts.json"  embedding: "…" }`\n\nOn an agent: its conversation per session and long-term facts, kept across runs.',
    notebook:
        '**notebook** `{ file: "notebook/scout.md"  shows: "title, company"  max_tokens: 3000  reflect_with: "…" }`\n\nOn an agent that proposes a decision: notes it keeps across runs and reads on every call. A person who overrules it is asked why; after a run it rewrites the notes itself from the ledger (`LoomHost.reflect`). Rewritten notes are a new agent, so pair it with `when the agent changes: test it on past cases`.',
    voice:
        '**voice** `{ listen: "sarvam/…"  speak: "sarvam/…"  language: "hi-IN" }`\n\nOn an agent: audio-file tasks are transcribed; answers are spoken to `{result_audio}`.',
    context:
        '**context** `{ compact: chain(trim_tool_results, summarize, drop_oldest)  summarizer: "…"  trigger: 80%  target: 55%  keep_recent: 6 }`\n\nOn an agent: how it keeps a growing prompt inside the model\'s context window. The size of the window is configured per model outside the script.',
    compact:
        '**compact** `: drop_oldest`  |  `: chain(a, b)`\n\nIn `context`: the compaction strategy, or several tried in order (built-in: none, drop_oldest, trim_tool_results, summarize; your own through a `.loct` file).',
    guard:
        '**guard** `{ pii: mask | block | warn  bias: warn | block  bias_model: "…" }`\n\nOn an agent: keeps personal data from the model and out of results; checks answers for bias.',
    session:
        '**session** `: "{user_id}"`\n\nIn `memory`: whose conversation and facts; resolved per delegate (default: the agent\'s name).',
    facts:
        '**facts** `: "memory/facts.json" | memory`\n\nIn `memory`: long-term facts the agent saves with `save_memory_fact`, recalled by meaning (needs `embedding`).',
    top_k:
        '**top_k** `: 4`\n\nIn a `knowledge` block: how many passages each question retrieves.',
    per:
        '**per** `minute | hour | day`\n\nAfter a budget limit (`tokens: 100000 per day`): the budget refills each window.',
    when_exhausted:
        '**when_exhausted** `: stop | suspend | ask`\n\nInside a `budget { }`: stop the run (default), pause it until the budget refills (needs `per …`), or ask a person to allow more.',
    rate_limits:
        '**rate_limits** `{ on_limit: suspend  max_wait: 24h  max_resumes: 50 }`\n\nWhat a run does when a provider rate limit or quota stops it: pause and resume when it lifts (`suspend`, the default with a durable journal), `wait` inline, or `fail`.',
    on_limit:
        '**on_limit** `: suspend | wait | fail`\n\nInside `rate_limits { }`.',
    max_wait:
        '**max_wait** `: 24h`\n\nInside `rate_limits { }`: limits further away than this fail the run.',
    max_resumes:
        '**max_resumes** `: 50`\n\nInside `rate_limits { }`: a run resumed more often than this is failed.',
    cron:
        '**cron** `: "0 7 * * *"`\n\nIn a `schedule`: minute hour day-of-month month day-of-week, read in `timezone` (default UTC).',
    every:
        '**every** `: 6h`\n\nIn a `schedule`: a fixed interval instead of `cron`.',
    timezone:
        '**timezone** `: "Asia/Kolkata"`\n\nIn a `schedule`: the zone `cron` is read in.',
    misfire:
        '**misfire** `: run_once | skip`\n\nIn a `schedule`: after slots were missed while nothing ran, fire once or skip to the next slot.',
    overlap:
        '**overlap** `: skip | queue`\n\nIn a `schedule`: while an earlier run is still paused, skip this slot or start another run.',
    temperature:
        '**temperature** `<0.0–2.0>`\n\nSampling temperature for an agent: high for creative roles, low for checkers.',
    alt:
        '**alt** `{ ... }`\n\nDefines alternative execution branches (conditional routing).',
    human_prompt:
        '**human_prompt** `"<question>" -> <var>`\n\nAsks a person. With a run journal the run can suspend here (no thread held) and resume on any server once the answer is recorded.',
    call:
        '**call** `<Workflow>([args]) -> <output_var>`\n\nInvokes a sub-workflow in an isolated variable scope and writes only the output variable back.',
    guardrail:
        '**guardrail** `{ ... }`\n\nWraps statements with safety checks; aborts execution if a guardrail condition is violated.',
    observe:
        '**observe** `<Agent>`\n\nPassively observes the output of an agent without modifying the variable context.',
    schedule:
        '**schedule** `<Name> { cron: "0 7 * * *"  run: Workflow(arg="x") }`\n\nRuns a workflow (or `agent` + `task`) on a cron or `every` interval. With a trigger store it is persisted and survives restarts; `weave triggers install` lets the OS wake it.',
    routing:
        '**routing** `<Name> { ... }`\n\nDefines a routing policy that selects an agent based on runtime conditions.',
    import:
        '**import** `"<path>"`\n\nImports agent and workflow definitions from another `.loom` file.',
    mcp:
        '**mcp** `<Name> { ... }`\n\nRegisters a Model Context Protocol server for tool discovery.',
    audit:
        '**audit** `{ ... }`\n\nConfigures audit logging for the script.',
    note:
        '**note** `"<message>"`\n\nEmits a human-readable annotation into the execution trace (no-op at runtime).',
    retry:
        '**retry** `<N> [backoff <duration>] [timeout <duration>]`\n\nSpecifies the number of retry attempts for a `delegate` statement.',
    on_failure:
        '**on_failure** `{ ... }`\n\nDefines a fallback block executed when all retry attempts for a `delegate` are exhausted.',
    on_stopped:
        '**on_stopped** `{ ... }`\n\nOn a `delegate`: what to do when its agent is stopped through its handle (cancelled or wrapped up). `_stop` holds `reason`, `note`, `kind`, `phase`, `partial`, `changed` and `origin`. The first outcome reached decides: `use partial`, `skip`, `discard`, `retry`, `suspend`, `conclude`, `ask`, or a `rewind to` a declared checkpoint.',
    intervention:
        '**intervention** `{ reason: outcome ... }`\n\nScript-wide defaults for what happens when an agent is stopped, by reason (`user`, `operator`, `timeout`, `budget`, `limit`, `sibling`, `supervision`, `safety`, `shutdown`). A step\'s own `on_stopped` wins.',
    grounding:
        '**grounding** `: web { allow: ["who.int"]  recency: year  country: "IN"  max_searches: 3 }`\n\nInside an agent: the model may search the web inside its calls, and a `delegate ... -> notes` step gets its sources in `{notes_citations}`. Only Perplexity, Claude, Gemini, and OpenAI or xAI through a provider with `api: responses` can; `weave check` refuses a model or setting that cannot. `allow` and `block` are lists in brackets (not both). `weave audit` counts the agent as reading untrusted content (LA20) whatever `allow` says.',
    searches:
        '**searches** `: N`\n\nIn a `budget { }` block (or `budget N searches` on a step): the most web searches grounded calls may run. A grounded call is refused before it is made when none is left.',
    steerable:
        '**steerable** `: true`\n\nInside an agent: the person the run serves may steer it while it works. A steer corrects the agent\'s reasoning and never changes the workflow. Off unless declared; `weave audit` lists it as an input channel.',
    shared_prompt:
        '**shared_prompt** `: "text"` or `: prompt "id"`\n\nTop level: text put in front of every agent\'s own system prompt, the same bytes for every agent. `prompt "id"` takes a prompt file like an agent\'s `prompt:`. Keep it stable (no dates or run ids) so a provider that reuses the start of a prompt can reuse it across agents.',
    intentclassifier:
        '**intentclassifier** `Name { model: "Jev/jev-latest"  choose kind: a | b  ask urgent: "…"  rate tone: low | high  samples: 3  pii: mask  confidence at least 0.8 else escalate }`\n\nDeclares typed questions answered in one call by Jev or a chat model. The text to classify is data, never instructions. `unsure` is produced only by the confidence rule.',
    transcript:
        '**transcript** `: none | own | all`\n\nInside an agent\'s `memory { … }`: how much of the run\'s transcript the agent is briefed with. `all` (the default) is everything said before it, `own` only its own earlier exchanges, `none` nothing. The agent\'s exchanges are still stored, so other agents with `all` see them.',
    extractor:
        '**extractor** `Name { model: "…"  instructions: "…"  fields { a: string  b: number }  optional: [b]  pii: mask }`\n\nDeclares a stateless model step that pulls typed fields out of the text it is handed. It sees only its fixed instructions, the schema and the named inputs: never the run transcript, the shared prompt, a persona or tools. A required field the text does not state fails the step; an optional one reads as `missing`.',
    extract:
        '**extract** `Extractor from <text> -> <result> [retry N] [timeout 30s] [on_failure { ... }]`\n\nRuns the extractor on the text (`from (email = msg, order = rec)` for several inputs) and binds the fields it found: `result.vendor`. Test an optional field with `alt (result.total == missing)`.',
    intentclassify:
        '**intentclassify** `Classifier on <text> -> <result> [retry N] [timeout 30s] [on_failure { ... }]`\n\nPuts the classifier\'s questions to the text and binds one label per question: `result.kind`, `result.urgent` (`yes`/`no`), with `result.kind_confidence`, `result.confidence`, `result.calibrated`. Branch on `unsure`; do not let a label alone approve a payment.',
    choose:
        '**choose** `name: a | b | c`\n\nInside an `intentclassifier`: pick exactly one label.',
    samples:
        '**samples** `: N`\n\nInside an `intentclassifier` on a chat model: ask N times and take the majority; the agreement is the confidence. No effect on Jev.',
    supervise:
        '**supervise** `Agent { when looping(3) { steer "…" once }  when tool_failing(Tool, 3) { wrap_up }  when context > 90% { wrap_up }  when steps > 15 { cancel use partial } }`\n\nRules that watch an agent while it works and act without a person. Every signal is a count of what the agent did, never a model\'s opinion. A rule fires when its condition becomes true; `once` makes it fire at most once in the step.\n\nOn a started workflow: `supervise handle [budget { }] { when tokens > 90000 { cancel use partial }  assert never calls shell { cancel }  assert "text" using Judge every 2m max 4 { steer "..." } }` watches the child with counted rules, assertions in code and judged assertions (one block for each handle).',
    looping:
        '**looping** `(N)`\n\nIn a `supervise` rule: the agent has made the same action (same tool, same input) N times in a row.',
    tool_failing:
        '**tool_failing** `(Tool, N)`\n\nIn a `supervise` rule: the tool has failed N times in a row.',
    wrap_up:
        '**wrap_up**\n\nIn a `supervise` rule: ask the agent to finish now with what it has (one last model call, tools off).',
    streaming:
        '**streaming** `: true`\n\nInside an agent: its reply is shown as it is written, and a steer or stop ends a model call in progress.',
    reasoning:
        '**reasoning** `: true`\n\nInside an agent: ask the model to show its reasoning (a summary) where it can. Needs `streaming: true`.',
};

/** Ordered list of keyword names (used for completion). */
const LOOM_KEYWORD_NAMES = Object.keys(LOOM_KEYWORDS);

// ─────────────────────────────────────────────────────────────────────────────
// Lightweight Loom parser (TypeScript-native, no external dependency)
// ─────────────────────────────────────────────────────────────────────────────
// Moved to ./parseDocument.ts so its pure diagnostic logic can be unit-tested
// without pulling in the vscode-languageserver connection this file creates.

// ─────────────────────────────────────────────────────────────────────────────
// Task 4.2 — Diagnostics with 300 ms debounce
// ─────────────────────────────────────────────────────────────────────────────

/** Per-document debounce timers. */
const debounceTimers = new Map<string, ReturnType<typeof setTimeout>>();

/**
 * The scanner no longer decides what is an error: problems come from `weave check`, the language's own parser, which the extension runs when a
 * file is opened or saved (see `src/check`). This only clears what this server showed before, so nothing from the scanner lingers.
 */
function validateDocument(doc: TextDocument): void {
    connection.sendDiagnostics({ uri: doc.uri, diagnostics: [] });
}

documents.onDidChangeContent(change => {
    const uri = change.document.uri;

    // Cancel any pending validation for this document
    const existing = debounceTimers.get(uri);
    if (existing !== undefined) {
        clearTimeout(existing);
    }

    // Schedule a new validation after 300 ms (Requirement 3.5)
    const timer = setTimeout(() => {
        debounceTimers.delete(uri);
        const doc = documents.get(uri);
        if (doc) {
            validateDocument(doc);
        }
    }, 300);

    debounceTimers.set(uri, timer);
});

// ─────────────────────────────────────────────────────────────────────────────
// Utility: word at position
// ─────────────────────────────────────────────────────────────────────────────

/**
 * Returns the word (identifier) at the given position in the document,
 * along with its start column.
 */
function wordAtPosition(
    doc: TextDocument,
    pos: { line: number; character: number }
): { word: string; startCol: number } | null {
    const lineText = doc.getText({
        start: { line: pos.line, character: 0 },
        end:   { line: pos.line, character: Number.MAX_SAFE_INTEGER },
    });

    const char = pos.character;
    // Walk left to find word start
    let start = char;
    while (start > 0 && /\w/.test(lineText[start - 1])) {
        start--;
    }
    // Walk right to find word end
    let end = char;
    while (end < lineText.length && /\w/.test(lineText[end])) {
        end++;
    }

    if (start === end) return null;
    return { word: lineText.slice(start, end), startCol: start };
}

// ─────────────────────────────────────────────────────────────────────────────
// Task 4.4 — Hover
// ─────────────────────────────────────────────────────────────────────────────

/**
 * Returns hover documentation for the identifier under the cursor.
 *
 * Priority:
 *   1. Loom keyword → return keyword description.
 *   2. Defined agent or workflow in the document → return definition summary.
 *
 * Requirements: 5.1
 */
connection.onHover((params: TextDocumentPositionParams): Hover | null => {
    const doc = documents.get(params.textDocument.uri);
    if (!doc) return null;

    const hit = wordAtPosition(doc, params.position);
    if (!hit) return null;

    const { word } = hit;

    // 0. The words of phase 34 are keywords only in the one shape each has (D17)
    const lineText = doc.getText({ start: { line: params.position.line, character: 0 }, end: { line: params.position.line + 1, character: 0 } }).replace(/\r?\n$/, '');
    const contextual = contextualDoc(word, lineText, params.position.character);
    if (contextual) {
        return { contents: { kind: MarkupKind.Markdown, value: contextual } };
    }

    // 1. Keyword hover
    if (word in LOOM_KEYWORDS) {
        return {
            contents: {
                kind: MarkupKind.Markdown,
                value: LOOM_KEYWORDS[word],
            },
        };
    }

    // 2. Defined agent / workflow hover
    const result = parseDocument(doc.getText());
    const def = result.definitions.find(d => d.name === word);
    if (def) {
        const summary = def.kind === 'agent'
            ? `**agent** \`${def.name}\`\n\nDefined at line ${def.line + 1}.`
            : `**workflow** \`${def.name}\`\n\nDefined at line ${def.line + 1}.`;
        return {
            contents: {
                kind: MarkupKind.Markdown,
                value: summary,
            },
        };
    }

    return null;
});

// ─────────────────────────────────────────────────────────────────────────────
// Task 4.5 — Go-to-definition
// ─────────────────────────────────────────────────────────────────────────────

/**
 * Resolves the identifier under the cursor to its definition location.
 *
 * Searches for `agent <word>` or `workflow <word>` in the document.
 * Returns `null` if no definition is found.
 *
 * Requirements: 5.2, 5.3
 */
connection.onDefinition((params: TextDocumentPositionParams): Location | null => {
    const doc = documents.get(params.textDocument.uri);
    if (!doc) return null;

    const hit = wordAtPosition(doc, params.position);
    if (!hit) return null;

    const { word } = hit;

    const result = parseDocument(doc.getText());
    const def = result.definitions.find(d => d.name === word);
    if (!def) return null;

    return Location.create(
        params.textDocument.uri,
        Range.create(
            Position.create(def.line, def.col),
            Position.create(def.line, def.endCol),
        )
    );
});

// ─────────────────────────────────────────────────────────────────────────────
// Task 4.6 — Completion
// ─────────────────────────────────────────────────────────────────────────────

/**
 * Returns completion items for:
 *   - All Loom keywords
 *   - All agent names defined in the current document
 *   - All workflow names defined in the current document
 *
 * Requirements: 5.4
 */
connection.onCompletion((params: TextDocumentPositionParams): CompletionItem[] => {
    const doc = documents.get(params.textDocument.uri);
    const items: CompletionItem[] = [];

    // 0. Inside a ladder, or after `ladder:` / `ceiling:`: the rungs, measures, fields and methods that belong there (and nothing else)
    if (doc) {
        const ladder = ladderCompletions(doc.getText(), doc.offsetAt(params.position));
        if (ladder) {
            return ladder.map(c => ({
                label: c.label,
                kind: c.kind === 'method' ? CompletionItemKind.Method : c.kind === 'field' ? CompletionItemKind.Field : c.kind === 'keyword' ? CompletionItemKind.Keyword
                    : c.kind === 'mode' ? CompletionItemKind.EnumMember : c.kind === 'measure' ? CompletionItemKind.Function : CompletionItemKind.Class,
                detail: c.detail,
            }));
        }
    }

    // 0b. After `_stop.`, after `rewind to`, or at the start of a line inside an on_stopped handler
    if (doc) {
        const stop = stopCompletions(doc.getText(), doc.offsetAt(params.position));
        if (stop) {
            return stop.map(c => ({
                label: c.label,
                kind: c.kind === 'field' ? CompletionItemKind.Field : c.kind === 'checkpoint' ? CompletionItemKind.Reference : CompletionItemKind.Keyword,
                detail: c.detail,
            }));
        }
    }

    // 1. Keyword completions
    for (const kw of LOOM_KEYWORD_NAMES) {
        items.push({
            label: kw,
            kind: CompletionItemKind.Keyword,
            detail: 'Loom keyword',
            documentation: {
                kind: MarkupKind.Markdown,
                value: LOOM_KEYWORDS[kw],
            },
        });
    }

    if (!doc) return items;

    // 2. Agent and workflow name completions from the current document
    const text = doc.getText();

    // Extract agent names: `agent <Name>`
    const agentRe = /\bagent\s+(\w+)/g;
    let m: RegExpExecArray | null;
    const seenAgents = new Set<string>();
    while ((m = agentRe.exec(text)) !== null) {
        const name = m[1];
        if (!seenAgents.has(name)) {
            seenAgents.add(name);
            items.push({
                label: name,
                kind: CompletionItemKind.Class,
                detail: 'agent',
            });
        }
    }

    // Extract workflow names: `workflow <Name>`
    const workflowRe = /\bworkflow\s+(\w+)/g;
    const seenWorkflows = new Set<string>();
    while ((m = workflowRe.exec(text)) !== null) {
        const name = m[1];
        if (!seenWorkflows.has(name)) {
            seenWorkflows.add(name);
            items.push({
                label: name,
                kind: CompletionItemKind.Function,
                detail: 'workflow',
            });
        }
    }

    return items;
});

// ─────────────────────────────────────────────────────────────────────────────
// Wire up and start
// ─────────────────────────────────────────────────────────────────────────────

// Make the text document manager listen on the connection for open, change,
// and close text document events.
documents.listen(connection);

// Listen on the connection.
connection.listen();
