# Changelog

## 1.14.0

- **`notebook { … }`** on an agent (Loom 6.3.0) is highlighted and has hover help: notes the agent keeps across runs and rewrites itself from what the people who overrule it say.

## 1.13.0

- **`batch for each`** (Loom 6.3.0) is highlighted, has hover help, and has a `batch-for-each` snippet: one `extract` or `intentclassify` per item, sent as one provider batch at about half the price.
- **Evaluate at batch price.** **Loom: Evaluate Workflow...** has a fourth choice that types `weave eval --batch --max-tokens <cap>` (the cap is `loom.observe.maxTokens`). It asks first: it is a real run with your keys, may take hours, and falls back to ordinary calls where a provider has no batch API.

## 1.12.0

- **The `feed` tool** is in the hover help of `use`.
- **Conditions.** `and`, `or`, `not`, `contains` and `size` are highlighted as operators, for the new condition forms of Loom 6.2.0.

## 1.11.0

- **The Loom Guide (phase 37).** A companion that explains, shows and asks while your coding agent builds the workflow, and never edits a file. It runs as an `llm4j-guide` agent of the assistant you already use: **Loom: Set Up the Guide** writes a Copilot custom agent (`.github/agents/llm4j-guide.agent.md`), a Claude Code agent (`.claude/agents/llm4j-guide.md`) and the `llm4j-guide` server in `.mcp.json` (other servers and any file you changed are left alone); **Loom: Open the Guide** opens it in Copilot Chat or in a terminal running `claude --agent llm4j-guide`. Its tools come from `weave guide-mcp`, which the extension also registers with the editor: it reads where the project stands, and asks the editor to open the graph, the review, the eval4j report, a file, a capped observed run, a terminal where you type a key with no echo, or an instruction you put in your agent's chat yourself. There is no network between them: requests and answers are files in `.loom/guide`.
- **Notes from the Guide.** When a stage starts failing or goes out of date, a first real result arrives, or your coding agent claims a stage the project does not show, a notice offers **Ask the Guide** (at most one every two minutes; `loom.guide.notices` turns them off), and the status bar counts the notes not yet discussed.
- **The walkthrough's second step is Meet the Loom Guide**, and in a later session a folder with a `.loom` script gets a one-time offer to set the Guide up (*Not now* and *Don't ask again* are remembered).
- **The whole documentation ships with the extension.** The language reference, the guide chapters, the tools catalog and pages, the core and Loom wikis, security, evaluation and the modules' READMEs are inside the bundled `weave.jar`, and the Guide searches and reads them (its `docs` tool) before it explains or recommends anything, so it knows every feature with no repository and no network. The same lookups are `weave guide-facts --search`, `--page`, `--section` and `--catalog`.
- **The Guide knows every shape Loom has.** When what you describe matches one (parallel branches, broadcast, routing by label, a bounded review loop, one task per item, an approval at the edge, a person asked mid-run, a schedule, steering, supervision, child workflows, checkpoints and rewind, durable runs, earned autonomy, and more), it says so with real enthusiasm, shows the few lines for your workflow from a tested pattern, and says what you would otherwise build by hand. The same list is `weave guide-facts --feature list`.
- **The Guide stays current.** At start-up the extension updates the Guide's agent files to this version's persona, but only the files it wrote and you have not changed; it creates nothing and brings back nothing you removed.
- **`.mcp.json` can be committed.** The Guide's entry is `weave guide-mcp ${CLAUDE_PROJECT_DIR:-.}`, with no path of your machine in it; Set Up offers to put `weave` on your PATH when it is not there yet.
- **Needs VS Code 1.101 or newer** (the editor's MCP server API). The journey in the Outline has eleven stages: *Design the harness* is the second.

## 1.10.0

- **`weave` for coding agents and every terminal.** **Loom: Make weave Available in Every Terminal** writes a launcher to `~/.llm4j/bin/weave` (Windows: `%USERPROFILE%\.llm4j\bin\weave.cmd`) and adds that folder to your shell profile after asking (macOS, Linux; `~/.bash_profile` for bash on macOS) or copies the PowerShell line that adds it to your user PATH (Windows). Nothing is written to your home folder until you run it; after that, this editor keeps the launcher up to date. The extension also carries ready-made launchers (`launchers/weave`, `launchers/weave.cmd`) that run its jar before it has ever started.
- **Set Up My Coding Agent says where weave is and how keys are set.** The `AGENTS.md` section tells the agent to run the workflow skill's launcher when its shell has no `weave`, and, before the first run that calls a model, to ask which models you want and whether you will run it yourself or deploy it, then hand you the lines `weave keys` prints for that route. Needs the engine with `weave keys`.

## 1.9.0

- **Integrations (phase 36).** Hover on `use:` lists `command`, and hover explains `operation`, `pin`, `paginate`, `list_auth` and `ok_exit`, and says that `isolation` and `image` also apply to `command` and `mcp` and that `auth` can be `invoker.NAME` in a remote `mcp` block. Three snippets (`tool-openapi`, `tool-command`, `mcp-server`) pass `weave check`. The new `check` findings (a pin that no longer matches, a `command` with no isolation) reach the editor through `loom/check` with no change of the extension. Needs the engine's phase 36.
- **Starter gallery.** *Loom: New from starter* offers `21-connect-a-system` (an OpenAPI operation and a command line that `weave connect` wrote), under *Connecting systems*. The reference lists the three new snippets.

## 1.8.0

- **Getting Started walkthrough.** *Loom: Open Walkthrough* (it also opens once, the first time the extension runs) takes you through setting up your coding agent, starting a workflow in agent chat, a zero-key demo and a tour of the commands.
- **Set Up My Coding Agent reaches every agent harness.** The four pipeline skills are also written to `.agents/skills` and `.github/skills`, and `AGENTS.md` gets a delimited Loom section, which tells the agent to run `weave check` and `weave review` (your own text is never touched; running it again changes nothing). When it finishes the starter prompt is on the clipboard, the chat opens with it typed in, and a notification offers *Open Agent Chat* and *Copy Starter Prompt*.
- **Loom: Open Tutorial** writes the tutorial web page with `weave guide tutorial` and opens it in your browser; the walkthrough links to it and shows the Loom logo.
- **New commands:** *Loom: Start a Workflow in Agent Chat* and *Loom: New Workflow from Starter...* (twenty starters in a grouped pick; no key needed). Categories now include AI, Testing and Visualization. Existing command IDs and keybindings are unchanged.

## 1.7.0

- **Tools that compute, check, edit and run (phase 35).** Hover on `use:` lists `compute`, `verify`, `scan`, `workspace` and `sandbox` (and the optional `search`, `documents`, `git` and `browser`), and hover explains `isolation`, `protect`, `network`, `image`, `serve_port` and `reaches`. Three snippets (`tool-workspace`, `tool-sandbox`, `tool-check`) pass `weave check`. The grammar does not list kinds. `substitution` is no longer a keyword: the setting is gone, since only `{name}` is ever replaced. Needs the engine's phase 35.

## 1.6.1

- **A shorter Marketplace page.** The README is now a one-screen overview: what the extension does in bullets, screenshots, how to start, and links into the repository. The full reference (every command, view, setting, snippet and keyboard key) moved to [REFERENCE.md](https://github.com/srijithunni7182/llm4j/blob/main/src/loom/vscode-loom/REFERENCE.md). Nothing in the extension changed.

## 1.6.0

- **Progress, signals and `wait any` (phase 34).** `progress { }` and `report { }`, `notify` (with `parent` and `sticky`), `wait signal`, `when signal`, `wait any` and `assert progress.field changes within` are highlighted **only in the one shape each has**: `report`, `progress`, `notify`, `signal` and `any` stay ordinary names as variables, parameters and handles, and are plain text in a string. Hover explains each where it is a keyword and says nothing where it is a name. Four snippets (`progress`, `notify`, `waitsignal`, `waitany`) pass `weave check`. Needs the engine's phase 34.

## 1.5.0

- **Starting and supervising workflows.** `start`, `wait`, `cancel`, `steer`, `supervise` on a handle and `assert` are highlighted and have hover help, with a `start` snippet that passes `weave check`. The graph draws a started workflow, a wait, a cancel and the rules that watch it, with a dotted line from the `start` to what uses its handle. Needs the engine's child runs (phase 33).

## 1.4.0

- **Remote agents (A2A).** `remote`, `agent_channel` and `ask`, with their settings `card`, `auth`, `require_signed_card`, `audience` and `max_questions`, are highlighted and have hover help; three snippets (`remote`, `agent-channel`, `ask`) that pass `weave check`. The graph draws a call to a remote agent and an `ask`, with its card host and timeout on the node. Go to definition, references and rename follow a remote's name. Needs the engine's A2A support (phase 32c). `expose` (with `text_input` and `max_input`) is highlighted and has hover help, with an `expose` snippet; `weave card` prints what an exposed workflow shows outsiders. Needs the engine's `expose` and `weave card` (phase 32d).

## 1.3.0

- **Media input.** `attach`, `media_root`, `media { max_bytes max_items }` and `media: unscanned` are highlighted and have hover help. Needs the engine's media input (phase 31e). A snippet is not offered: an `attach` needs a file under `media_root`, so a snippet cannot be checked as a script on its own.
- **Prompt caching.** `cache: true | false` on an agent is highlighted and has hover help. Needs the engine's prompt caching (phase 31a).
- **Evaluator over-caution limit.** `false_alarm_limit` on an `evaluator` is highlighted and has hover help. The `in [A, B]` routing allow-list and `results[key]` use words that were already highlighted. Four snippets: `evaluator` (an evaluator with `false_alarm_limit` and the policy it checks), `check`, `use` (a tool call after a person approves) and `for-each-max` (a bounded fan-out with `on_too_many`). Needs the engine's false-alarm limit (phase 28).
- **The idea behind it.** The marketplace text now says what the extension is for: a workflow written as a language can be reviewed by people and checked by tools, with a link to the thirteen mistakes and what you see for each.
- **Review.** The Human oversight lens is on by default and the panel shows the new rules LH05, LH06 and LR11. Needs the engine's review changes (phase 27c).
- **Call a tool yourself.** `use Tool(...)`, `approve` and `on_declined` on a step are highlighted, and the graph draws a `use` step. Needs the engine's `use` statement (phase 27b).
- **Leak guard.** `prompt_leak` and `internal_refs` in an agent's `guard { }` are highlighted. Needs the engine's leak guard (phase 26).
- **Policies and checks.** `policy`, `evaluator` and `check … against … using` are highlighted, and the graph draws a `check` step. Needs the engine's policy support (phase 26).
- **Tool effects.** `effect:` and `effects:` on a tool (and `effects:` in an `mcp` block) are highlighted. Needs the engine's tool effects (phase 27a). The quick fix that declares an assumed effect arrives with the review changes (phase 27c).
- **Bounded fan-out.** `for each … max N` and `on_too_many` are highlighted and explained on hover; the graph shows a `for each` bound. Needs the engine's bounded fan-out (phase 25).
- **Extractors.** The `extractor` and `extract` words are highlighted and have hover help, and two snippets: `extractor` (a stateless step that pulls typed fields out of text) and `extract`. The graph draws an `extract` step like a classification. Needs the engine's extractor support (phase 24).
- **Who sees what was said before.** The agent details card shows what each agent sees ("everything said before it", "its own earlier exchanges", "nothing said before it") and whether it is left out of the shared prompt; `transcript` has hover help.

## 1.2.1

- **The Loom tutorial comes with the extension.** The engine it carries now includes the tutorial as a web page: run `weave guide tutorial` in a terminal to write `loom-tutorial.html` and open it in a browser. It covers the language from a first workflow to running in production, with diagrams and fifteen starter workflows.
- The engine is now the 6.2.0 build.

## 1.2.0

- **Clicking a finding in the Review panel no longer moves your editor.** A click (or Enter) selects the finding and its step; **Go to source**, or Ctrl+Enter / Cmd+Enter, opens the file. Set `loom.review.openSourceOnClick` to `true` to get the old behaviour back.
- **The Workflow Outline is never blank.** With a folder of `.loom` files and none open, it lists the workflows in the folder (click one to open it); with a Loom file open, it shows that file's steps first. With no folder open it says so and offers to open one, and a failure to read it is shown as a row with the fix. It refreshes when a `.loom` file is created, changed, deleted or renamed.
- **Loom: Set Up My Coding Agent** is offered once. When you open a folder that has a `.loom` file and no coding-agent set-up, a notification asks whether to set it up (*Set up*, *Not now*, *Don't ask again*). *Not now* is remembered for that workspace, *Don't ask again* for all of them, and it writes nothing until you choose; *Set up* runs the same command as the welcome view's button, which shows what it will write first.
- The engine this extension carries now reports whether it is a release or a development build, and which commit (`weave --version`).

- A string with `\"` no longer ends early in the editor.
- **The Outline shows how far the project is.** A *Project progress* group at the top lists the ten stages of `weave next` with an icon and a word for each state (done, failing, not started, skipped, stale), marks the next step, and a click types that step's command into a terminal for you to run. It asks the engine at most once in three seconds and keeps the last answer when the engine is busy; without Java it says progress needs the engine.
- **The status bar shows the next step** (`Loom 4/10 · The script checks clean`); clicking it types that step's command into a terminal. The Outline and the status bar ask again when a file under `eval/`, `EVAL_DESIGN.md`, a `*.test.yaml` or a `.loom` file changes, not only on a `.loom` save.
- **Loom: Run Once With a Cap…** (also a button on the Outline) starts the first real run with the cap as the first question, the worst-case estimate beside it, then any inputs, and types `weave run … --max-cost` (or `--max-tokens`) into a terminal. Nothing runs until you press Enter.

- **The graph draws a `parallel` block as lanes.** In the Flow view the block forks into one lane per branch (named for its agent), each step's `on_failure` handler hangs under it on a dashed edge, and the lanes join before the next step. The Outline view lists the branches under the block. Needs this version's engine (`weave` 6.2.0); a graph from an older engine still draws as before.
- **Consecutive `set` steps are one small card** ("sets 3 variables") that opens to list each name and value; choosing one selects that step, with its own line. `loom.graph.groupSets` (default on) turns it off.

## 1.1.0

- `weave` works in VS Code's integrated terminals. The extension carries the Loom command line, and now adds it to the PATH of terminals (after your existing entries, so a `weave` you installed yourself still wins), so every `weave` command in the guides works there with nothing else installed. It applies to terminals opened after the extension has started. The setting `loom.terminal.addWeaveToPath` (default on) turns it off.
- The documentation says where `weave` comes from, for people who use it outside VS Code.

## 1.0.2

- The README opens with what Loom is (a short, checked sample script) and what the extension covers beyond the language, from describing a workflow to shipping it, and the package description says the same. The journey table comes right after it.

## 1.0.1

- The Marketplace page shows the settings as a list instead of a table that it failed to draw, and the three settings whose default is empty say so. The repository entry in the manifest names its type (`git`).

## 1.0.0

- The rest of the journey in the editor: **Loom: Run Tests**, **Loom: Evaluate Workflow...** (mock run, dataset check, starter dataset), **Loom: Run With Live Page...** (a real run, asks first, capped by `loom.observe.maxTokens`), **Loom: Write Deployment Files...** (Docker, Compose, Kubernetes), **Loom: What Should I Do Next?** and **Loom: Show All Commands (weave man)**. Each types one `weave` command into an integrated terminal.
- **Loom: Set Up My Coding Agent** (was *Install the Loom Skill in This Project*): choose Claude Code, `AGENTS.md` (Codex, Copilot agent mode, Gemini, Cursor and others), GitHub Copilot or Cursor; it writes the file each reads, keeping what you wrote in it. The text points the agent at `weave man` (the command reference) and the loop and rules for working with Loom. The welcome view has a button for it.
- Generate and change a workflow from the editor: **Loom: Generate Workflow...** asks what it should do, opens the plan for you to read and edit, then builds the project and shows which checks it passed; **Loom: Change Workflow...** shows the model's change as a diff with the review and cost difference, and applies it only when you say so (a change that makes things worse needs a second confirmation). It runs `weave generate` as a process of its own; settings `loom.generate.model`, `maxCost`, `maxTokens`, `prices`.
- Debugging: press F5 on a `.loom` file, or click **Debug** above a workflow (new command **Loom: Debug Workflow**), to step through it with breakpoints (a line, a condition, an agent), the variables with the statement that set each, step over / in / out, **step back**, and editing a variable. Models are mock and nothing is sent or written; live models ask first and run under a cap. It runs the engine's `weave dap`.
- Editing that knows your script: go to definition and find references for agents, workflows, tools, classifiers, decisions, checkpoints, prompt files, imports and variables; rename that changes every use in every file as one undoable change (and refuses, changing nothing, when it cannot be done safely); completion that offers only what fits and passes `weave check` (the fields of a variable after its dot, the labels of an enum after `==`, agents after `to`, the checkpoints of the workflow after `rewind to`); hover with models, tools, types and allowed values; an outline with checkpoints and variables; signature help for `call`. They come from the same parser that runs your workflows (the new `weave symbols`), also for a half-typed script and for an import you have changed but not saved. Setting `loom.semantic.enable`.
- Limits you can set and one clear message when something is limited: `loom.serve.memoryMb` and `loom.serve.timeoutMs`; a missing or too-old Java, an engine that keeps stopping, a slow engine and a protocol mismatch each say so once in the status bar (new command **Loom: Java Requirements**). An engine that stops answering is restarted by itself.
- The Review panel is easier to see and use: it keeps its controls readable in light, dark and high-contrast themes (and in forced-colour modes), nothing runs off the side at a 200 % zoom, and the summary strip wraps instead of overlapping.

- Loom Review, layouts and triage: the panel has three layouts (**Split**, **Outline**, **List**) over the same data, and every finding can be fixed (safe fixes at once, others after you have seen the change), accepted with a reason and a scope, dismissed on this machine, explained, or recorded in a baseline, each as one change you can undo. The lightbulb offers the same. New commands **Loom: Apply Safe Fixes**, **Explain Review Rule**, **Restore Dismissed Findings**, **Accept All Existing Findings (Baseline)**; setting `loom.review.layout`.

- Loom Review: **Loom: Review Workflow** opens a panel with the findings of `weave review` and the workflow graph side by side, linked both ways (click a finding to see its step and line, click a step to list its findings, move the cursor to select the finding on that line), with a summary strip (findings, cost, time, effects, lenses, the lethal trifecta), filters and grouping, and a stale marker that appears the moment you edit. Findings also show as squiggles and Problems entries (source `loom-review`), a status-bar count and a CodeLens above each workflow. Open findings never stop Run. New settings `loom.review.*`.

- The Loom engine: the extension starts one `weave serve` process per window and asks it for checks and graphs, so feedback does not wait for a Java process to start (about 5 ms warm). It runs nothing and writes nothing and reads only the folders you have open. If it cannot start, or stops repeatedly, the extension runs `weave` for each request as before and the status bar says so. New commands **Loom: Restart Engine** and **Loom: Show Engine Log**; the new setting `loom.javaPath` (the older `loom.graph.javaPath` still works).

- Providers: the hover text of `provider` lists the new kinds (`openai`, `xai`, `kimi`, `qwen`, `perplexity`, `openai_compatible`) and their options (`api:` for OpenAI, `header:` and `query:` for the generic kind). `weave check` reports their mistakes on the line it names. 

- Web grounding: `grounding`, `recency`, `max_searches` and `searches` are highlighted, `grounding` and `searches` have hover text, and there is an `agent-grounded` snippet. `weave check` (which draws the squiggles) refuses a model or setting that cannot ground, on the line it names, and `weave audit` shows rule LA20.

- Classification: `intentclassifier`, `intentclassify`, `choose`, `samples` (and `rate` and `confidence` where they are a classifier's) are highlighted and have hover text, there are two snippets (`intentclassifier`, `intentclassify`), and the workflow graph draws a classify step with its backend (`Jev · calibrated` or `chat model · uncalibrated`) and its labels.

- `halt`, `set` and `return` are highlighted, `is ok` / `is not ok` read as a condition, and there are four snippets (`halt`, `set`, `return`, `isok`). The graph draws a halt as an "Ends the run" step that goes straight to the end, and `set` and `return` as steps of their own.

- `shared_prompt` is highlighted and has hover text.

- `supervise`, `when`, `looping`, `tool_failing` and `wrap_up` are highlighted with hover text, and there is a `supervise` snippet.

- Interventions: `on_stopped`, `intervention`, `steerable`, `streaming`, `reasoning`, the outcomes (`use partial`, `skip`, `discard`, `suspend`, `conclude`, `ask`) and `_stop.reason`, `_stop.note` and the other fields of a stop are highlighted and have hover text; three snippets (`agent-steerable`, `on-stopped`, `intervention`).
- Completion: the fields after `_stop.`, only the checkpoints declared above after `rewind to`, and the outcomes inside an `on_stopped { }` handler.
- The Flow view draws an `on_stopped` handler on a dotted *stopped* line and a rewind on a dashed *sent back* line, with a key (also in the exported picture). The shared renderer used by the eval4j report does the same.

- Workflow graph, redesigned: three views of the same graph (**Outline**, **Focus**, **Flow**; keys 1, 2, 3) over a main-path rail with the numbered `// 1. Title` comments of the script as sections, a breadcrumb that follows the selection, an inspector, and illustrated step kinds (agent, task, verdict, safety outcome, approval, branch, loop, person, note, exit, sleep as a shut eye, and more). Each agent's tools show on its steps, in the inspector and in an "Agents and their tools" list. A workflow with no `end` (a loop with a sleep) is shown and labelled "runs until stopped". **Export PNG** saves the current view as a picture beside the script. Copy Mermaid is unchanged. Clicking a step only selects it; **right-click** (or Shift+F10) opens a menu with Go to file, Open prompt, Open workflow and Focus. The graph shows no line numbers.
- Ladders: `ladder`, `rung`, `measure`, `climb`, `slip`, `sample`, `escalate`, `climbing`, `ceiling` and `proposes` are highlighted; durations (`30d`), percentages (`90%`) and decimals are numbers; the mode after `mode:` is told apart.
- Completion inside a ladder: the ladders of the file after `ladder:`, the rungs after `ceiling:` and `slip to`, the three modes after `mode:`, the measures (yours, `dangerous`, and the standard ones when `loom/autonomy` is imported) and the fields of a case inside the brackets of a collection method, the methods and fields of a collection after a dot, the parts of a ratio after `rate(...).`, and the words of a rung at the start of a line.
- A ladder's mistakes are underlined on the line `weave check` reports, with its guess.

First release on the Visual Studio Marketplace.

- Syntax highlighting, snippets and language configuration for `.loom` and `.loot` files.
- Diagnostics, workflow outline and go-to-definition from the bundled language server.
- **Loom: Show Workflow Graph**: the workflows of a script as a flowchart that follows `import`s and `call`s, with hover details,
  refresh on save and *Copy Mermaid*.
- Commands: Run Workflow, Create Prompt File, Open Guide, and Install the Loom Skill in This Project (so a coding agent writes Loom
  correctly), all through the bundled `weave` command line, which needs Java 17 or newer on the machine.
