# The stack: one agent to a whole organisation of them

[← Back to the README](../README.md)


Each module answers the question the previous one raises.

What connects them is that the workflow is a language: its architecture can be reviewed by people and checked by tools, instead of being a convention spread through code. See [Architecture you can review](REVIEWABLE_ARCHITECTURE.md).

```mermaid
flowchart LR
    A["<b>ai-agent4j</b><br/>agents, tools, providers"] --> L["<b>Loom</b><br/>workflows that run for days"]
    A --> E["<b>Engram</b><br/>memory that stays sharp"]
    A --> X["<b>Addons</b><br/>local embeddings, vector stores"]
    A --> T["<b>Tools</b><br/>webhook, email, http, file, shell, sql,<br/>compute, verify, scan, feed, workspace, sandbox"]
    A --> V["<b>eval4j</b><br/>tests for agents"]
    L --> I["<b>loom-inspect + Fabric</b><br/>watch runs live"]
    L --> G["<b>Your application</b>"]
    E --> G
    X --> G
    T --> G
    T --> L
    V -.->|gates the build| G
```

### 🏗️ [ai-agent4j](../src/ai-agent4j/): *"How do I build an agent?"*

The core library: a 1.2 MB jar, 13 dependency jars (about 8.5 MB) and no vendor SDKs.

- **Reasoning and acting.** ReAct agents reason, call tools, and correct themselves.
- **Where tools come from.**
  - your own classes;
  - built-ins such as a calculator and web search;
  - any REST API, via its [OpenAPI spec](../src/ai-agent4j/wiki/OpenAPI-Tool.md) (the `ai-agent4j-tools-openapi` module);
  - any [MCP server](../src/ai-agent4j/wiki/MCP-Integration.md).
- **Building blocks.**
  - Memory: [short-term and semantic](../src/ai-agent4j/wiki/Memory-and-Persistence.md).
  - Knowledge: [RAG](../src/ai-agent4j/wiki/RAG-Support.md) and [knowledge graphs](../src/ai-agent4j/wiki/Knowledge-Graphs.md).
  - Behaviour: [personas](../src/ai-agent4j/wiki/Agent-Personas.md), delegation between agents, and scheduling.
- **Providers and grounding.** Nine hosted vendors and any OpenAI-style server behind one contract, and web search with typed citations as a request option ([Web-search grounding](../src/ai-agent4j/wiki/Web-Search-Grounding.md)).
- **Voice.** Speech-to-text and text-to-speech in Indian languages, through Sarvam.
- **Built to see inside.** Every agent explains itself, with audit trails, PII masking and confidence
  scores ([xAI](../src/ai-agent4j/wiki/xAI_BEYOND_BLACK_BOXES.md)).
- **Built for production.** [Budgets and rate limits](../src/ai-agent4j/wiki/Budgets-and-Rate-Limits.md) keep
  a runaway loop from becoming a runaway bill.

### 🧵 [Loom](../src/loom/ai-agent4j-loom/): *"How do many agents work together, reliably, for days?"*

One agent is a function call. A business process is many agents, people and hours of waiting.
Loom is a small language for exactly that. The agents reason; **the script governs**:

```text
budget { tokens: 100000 per day  when_exhausted: suspend }

workflow Digest(topic) {
    delegate "Find today's news on {topic}" to Researcher -> findings expecting { items: list }
    for each item in findings.items { delegate "Summarise {item.url}" to Writer -> summary }
    human_prompt "Publish today's digest? (yes/no)" -> go
    alt (go == "yes") { handoff "Publish" to Publisher }
}

schedule Morning { cron: "0 7 * * *"  run: Digest(topic="AI agents") }
```

What the runtime does for you:

- journals every step, so runs survive restarts;
- waits for people without holding a thread;
- pauses on rate limits and resumes when they lift;
- enforces budgets before each call;
- runs on schedules without a hosted platform;
- runs the parts too important to leave to a model as **tasks**: plain Java behind a `run` step, no tokens, journaled, never repeated by a crash if it changes things, and never callable by a model ([Tasks](../src/loom/ai-agent4j-loom/LOOM_GUIDE.md#tasks-deterministic-steps-run));
- ships tools usable from the script with no Java: `webhook`, `email`, `http`, `file`, `shell`, read-only `sql`, `compute`, `verify`, `scan`, `feed`, `workspace` and `sandbox`, with a journal so a crash never sends the same message twice ([Generic Tools](../src/loom/ai-agent4j-loom/LOOM_GUIDE.md#generic-tools), [daily digest sample](../src/loom/ai-agent4j-loom/samples/digest/));
- lets an agent **earn its autonomy**: it proposes, a person decides, and a ledger of both moves it from `watch` to `suggest` to `act` (and back) on evidence, with a prompt change tested on your past cases before it goes live ([Earned Autonomy](../src/loom/ai-agent4j-loom/LOOM_GUIDE.md#earned-autonomy));
- asks you on Telegram when it needs a person, and carries on when you reply, so it can run on a machine nobody sits at ([Answering from Your Phone](../src/loom/ai-agent4j-loom/LOOM_GUIDE.md#answering-from-your-phone));
- calls and serves **other organisations' agents** over A2A (`remote`, `ask`, `expose`, `weave card`): what comes back is untrusted, a send is never repeated by a crash, and llm4j runs no server ([A2A](a2a/README.md));
- finds problems with `weave check` before anything runs.

👉 [Loom overview](../src/loom/ai-agent4j-loom/README.md) · [**Why Loom?**](../src/loom/ai-agent4j-loom/WHY_LOOM.md) ·
[Language guide](../src/loom/ai-agent4j-loom/LOOM_GUIDE.md)

### 🔭 [loom-inspect and Fabric](../src/loom/loom-inspect/): *"What is a workflow doing right now, and has it gone wrong?"*

A workflow that runs for days needs a window, not a log file. The optional **loom-inspect** add-on serves a live page for
a process (`--observe`); **Fabric** is a standalone server that many processes report to, with one tab per process and
workflow.

- **See it.** Tokens and cost, which agent and tool is active, the workflow graph with the running step marked, sleeps and
  pauses, autonomy ladders; each agent's context window and what compaction cut; tool and task health across every run.
- **Go back.** A time bar shows a run as it was at any point; a Runs list finds any run; Pause holds the page still.
- **Flag it.** Looping calls and answers, failing tools, a run that broke and which step did it, a context nearly full,
  figures with no source, the lethal trifecta, suspected injection, refused access. The thresholds live in a file beside
  the script, or centrally on Fabric's Configuration page, never in the script.
- **Steer it.** Pause, resume, suspend and stop from the page (admin only, audited), even for a process on another machine;
  replace a secret's value on an embedded page.
- **Never lose it.** Events go to a local on-disk outbox first, so a server that is down never slows a workflow.
- **Standard.** OpenTelemetry-shaped records, optionally exported to any OTLP endpoint.

- **Set it up with an agent.** The `llm4j-loom-deployer` skill brings up Fabric, launches the application and teaches the
  pages; its siblings `llm4j-workflow-guide` (builds and tests the workflow first) and `llm4j-harness-design` (designs the
  harness before that) and `llm4j-eval-design` (designs how it will be evaluated, before the dataset is built) come earlier in the path; `llm4j-workflow-patterns` (picks the shape) starts it, and `llm4j-run-debugging` (why a run went wrong) is there whenever one does ([the skills](PUBLISHING_SKILL.md)).

👉 [Observability guide](OBSERVABILITY.md) · [Fabric server](../wiki/Fabric-Server.md) · [Deployer skill](../wiki/Deployer-Skill.md) ·
[Try it with no model](../src/examples/fabric-sim/README.md)

### 🧠 [Engram](../src/engram/engram-core/): *"How does an agent remember without drowning in context?"*

Long conversations bloat prompts and dilute attention. Engram replaces the growing transcript with a
**retrieve-and-synthesise loop**:

- it extracts the facts that matter;
- it writes a short, task-specific briefing for each turn;
- it corrects its own memories as new information arrives.

The prompt stays small and sharp however long the relationship runs.
👉 [Agentic workflows with Loom and Engram](AGENTIC_WORKFLOWS_GUIDE.md)

### 🧩 [Addons](../src/ai-agent4j-addons/): *"How do I keep my data private and my costs at zero?"*

The heavy-lifting pieces, kept out of the core so it stays light:

- **Local embeddings**: ONNX and DJL models on your own machine, with no API calls and no per-token cost.
- **Persistent vector stores**: PostgreSQL with pgvector, or Pinecone.

### 🔧 [Tools](../src/tools/ai-agent4j-tools/): *"How do I let an agent act on the world safely?"*

Ready-made tools built for the case where the model picks the arguments: `webhook` (Slack, Discord, Teams),
`email`, `http`, `file`, `shell` and read-only `sql`. Each has allow-lists, size and time limits, secrets scrubbed from
every result, and a journal so a crash never repeats a send. Use them from Java, or from a Loom script with no Java.
The contracts they implement (`ToolKind`, `Effectful`, `EffectJournal`) live in the core `ai-agent4j`; this module is the
implementations, with [its own documentation](../src/tools/ai-agent4j-tools/docs/README.md).

### 🏷️ Classification (since 6.1.0): *"Which of these is it?"*

Routing a message and judging a reply need an answer from a fixed set, not prose. A `Classifier` takes typed questions (a choice from your labels, a yes/no, a point on a scale) and returns typed answers that can never contain a label you did not offer. It is in ai-agent4j ([Classification](../src/ai-agent4j/wiki/Classification.md)), runs on any chat model or on Jev, TypeSafe AI's decision model, through one model string; Loom scripts use it as `intentclassifier` and `intentclassify` ([guide](../src/loom/ai-agent4j-loom/LOOM_GUIDE.md)); eval4j judges and compares backends with it ([LLM-as-judge](../src/eval4j/docs/LLM-AS-JUDGE.md)). On our own sets Jev matched the chat models on routing and judging at a fraction of the time and cost, and is not recommended as the only guard on a dangerous action ([the study](specs/07-classifier/STUDY_REPORT.md)).

### 🧪 [eval4j](../src/eval4j/): *"How do I know it works, and keeps working?"*

Agents are non-deterministic, which is no excuse for not testing them. eval4j is a testing framework
built for Java, not ported from Python:

- **AssertJ assertions on what agents did**: which tools they called, in what order, and how confident
  they were.
- **LLM-as-judge conditions**: correctness, relevancy, groundedness, hallucination, task completion,
  bias and toxicity.
- **YAML golden datasets**, run through plain JUnit 5.
- **Pass-rate thresholds** for noisy judges.

It runs in `mvn test`, next to the rest of your suite. 👉 [Why eval4j?](../src/ai-agent4j/wiki/WHY_EVAL4J.md)

**Premium dashboarding capability for evaluation runs**, free and local. 👉 [See every view](../src/eval4j-report/docs/USER-GUIDE.md)

<a href="../src/eval4j-report/docs/USER-GUIDE.md"><img alt="The eval4j dashboard: overview, run comparison, dimension drill-down and Loom workflow trajectory" src="../src/eval4j-report/docs/images/montage.png" width="100%"></a>

### Together

**Put together**, it is a complete alternative ecosystem:

- ai-agent4j gives agents that are **objects**;
- Loom arranges them into **processes** that survive the real world;
- Engram and the addons give them **memory and knowledge**;
- eval4j turns quality into a **build gate**.

It's all Java, on the JVM you already operate, monitor and trust.

