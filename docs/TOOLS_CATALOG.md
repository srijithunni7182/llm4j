# 🧰 Tools catalog

Every ready-made tool llm4j ships, what it can do for your agent, and what stops a mistaken or hostile model from misusing it.

A model that can only talk is a chatbot. A model that can post to Slack, call an API, edit a codebase, run its tests and open a branch is a colleague. The catch is that **the model, not you, chooses the arguments**. Each tool here is built for that case: the limits are in the code, not in a prompt, and every limit is a test.

Sixteen purpose-built tools in two groups: twelve **light tools** in one module that needs only the core and Jackson, and four **extras** you add only when you want them. Beside them, two **connectors** turn an [OpenAPI spec](#-openapi) or an [MCP server](#-mcp) into tools, and a few [simple tools](#-also-built-into-the-core) come with the core library.

## 🗺️ At a glance

| | Tool | One line | Needs approval? |
|---|---|---|---|
| 📣 | [`webhook`](#-webhook) | Post to Slack, Discord, Teams or any JSON endpoint | No (fixed, secret URL) |
| 📧 | [`email`](#-email) | Send mail, to fixed or allow-listed recipients | Fixed recipients: no |
| 🌐 | [`http`](#-http) | Call a REST API under a fixed base URL | Yes, for any method but `GET` |
| 📁 | [`file`](#-file) | Read and write text files in one directory | Not for `read` |
| 🖥️ | [`shell`](#-shell) | Run a few named programs, with no shell | Yes, or `unattended: true` |
| 🗄️ | [`sql`](#-sql) | Read-only queries and schema lookup | No (reads only) |
| 🧮 | [`compute`](#-compute) | Exact arithmetic, dates, JSON and CSV figures | No (reaches nothing) |
| ✅ | [`verify`](#-verify) | A test report or schema check, as typed counts | No (runs nothing) |
| 📰 | [`feed`](#-feed) | Read an RSS or Atom feed's newest items | No (reads) |
| 🕵️ | [`scan`](#-scan) | Find secrets, personal data and (with `rules: injection`) prompt injection: where, never what | No (changes nothing) |
| 🛠️ | [`workspace`](#-workspace) | Read, patch, search and snapshot a directory | When it can write |
| 📦 | [`sandbox`](#-sandbox) | Run allow-listed programs on a workspace, isolated | Yes, or `unattended: true` |
| 🎛️ | [`command`](#-command) | A command line you wrote, with typed holes the model fills | Yes (it always changes something) |
| 🔎 | [`search`](#-search) | Web search through a provider you choose *(extra)* | No |
| 📄 | [`documents`](#-documents) | Text of PDF, DOCX and HTML, with page numbers *(extra)* | No |
| 🌿 | [`git`](#-git) | Status, diff, commit and an approved push *(extra)* | Yes, for a push |
| 🧭 | [`browser`](#-browser) | Drive a real Chrome, every request checked *(extra)* | Yes, when a click can order, pay or post |
| 🔌 | [`openapi`](#-openapi) | One tool per operation of any REST API with an OpenAPI spec | Your call: each tool declares its effect |
| 🧩 | [`mcp`](#-mcp) | The tools of any Model Context Protocol server, local or remote | Your call: declare each tool's effect |

## 🧱 What every tool gives you

These hold for every tool in this catalog, so the sections below don't repeat them.

- 🔒 **The model can't widen its own reach.** Hosts, paths, programs, recipients and methods are fixed by you. The model supplies only what you leave open.
- 🔑 **Secrets stay secret.** A key is given as `env.NAME` or `secret.NAME`, never as text in a script, and is scrubbed (plain, URL-encoded and Base64) from everything a tool returns, traces and errors included.
- 🧯 **A tool never throws at the agent.** A refusal comes back as text starting `Error:`, so the agent can react.
- 🌍 **Network tools can't be turned on your own network.** Loopback, private and cloud-metadata addresses are refused (SSRF), requests stay under the declared base URL, and TLS verification is never off.
- 📏 **Everything is bounded:** response sizes, output, rows, time, requests and retries.
- 📒 **Side effects are journaled.** A retry, resume or rewind after a crash recognises a send already made instead of sending it twice.
- 🔍 **`weave audit` sees them.** Each tool describes itself to the audit: what it reaches, what it changes and which of its results are untrusted text. See the [safety model](../src/tools/ai-agent4j-tools/docs/safety.md).

---

## 💬 Talk to the outside world

### 📣 `webhook`

**Tell your team when something happens.** Posts a message to Slack, Discord, Microsoft Teams or any JSON endpoint.

- Formats for `slack`, `discord`, `teams` (an Adaptive Card) and plain `json`.
- Waits out a `429` as long as the server asks, and retries a `5xx`.
- **Safe by design:** the webhook URL is a secret fixed in the script. The model supplies the text and an optional title, never the destination.
- Optional `idempotency` so a replay after a crash doesn't post twice.

```text
tool Slack { use: webhook  url: env.SLACK_WEBHOOK  format: slack }
```

📖 [Reference](../src/tools/ai-agent4j-tools/docs/webhook.md)

### 📧 `email`

**Let an agent write to people without letting it write to anyone.** Sends mail over SMTP, or writes `.eml` files to an outbox so you can see what *would* go out.

- Recipients are **fixed** (`to:`) or chosen by the agent from an **allow-list** of patterns (`allow_to: "*@example.com"`).
- A cap on messages per run (`max_per_run`) that holds across a resume, because it is counted from the journal.
- Optional attachments from inside the base directory.
- **Safe by design:** no header injection, STARTTLS required by default, and if one recipient is refused nobody gets the message.
- `outbox:` mode needs no mail library or server: ideal for development and tests.

```text
tool Support { use: email  host: "smtp.example.com"  username: env.SMTP_USER  password: env.SMTP_PASSWORD
               from: "support@example.com"  allow_to: "*@example.com"  max_per_run: 5 }
```

📖 [Reference](../src/tools/ai-agent4j-tools/docs/email.md)

### 🌐 `http`

**Plug an agent into any REST API.** Calls an API under a fixed base URL.

- Allowed **methods** and **path patterns** are yours (`allow_paths: "/repos/*, /search/*"`); the agent can't set headers or the host.
- Auth by header or query parameter, with the credential as a secret.
- Queries and JSON bodies are built for the agent; only text, JSON, XML and form responses come back, capped in size.
- Can reach a program a [`sandbox`](#-sandbox) serves, on that one port and only while it runs (`reaches:`), so an agent can test the app it just built.

```text
tool Github { use: http  base_url: "https://api.github.com"  auth_header: "Authorization"  auth_value: env.GITHUB_TOKEN
              allow_paths: "/repos/*, /search/*" }
```

📖 [Reference](../src/tools/ai-agent4j-tools/docs/http.md)

### 🔎 `search` *(extra)*

**Give research agents the web, on your terms.** Web search through a provider you choose, key and pay for. The Brave Search API is the reference provider; another service is one small class.

- Results are `{title, url, snippet}`, bounded, and **always treated as untrusted text**, because a page can carry instructions.
- One host reached over HTTPS, and nothing else.
- Quotas and terms you have agreed to, instead of whatever a free scraper allows.

```text
tool Web { use: search  provider: brave  api_key: secret.BRAVE_SEARCH_KEY  max_results: 5 }
```

📖 [Module](../src/tools/extras/ai-agent4j-tools-search/README.md)

### 🧭 `browser` *(extra)*

**For pages that need their scripts to show anything, or an app you have just built.** Opens, reads, clicks, fills and screenshots pages in a Chrome or Chromium you have installed, over the DevTools Protocol with the JDK's own WebSocket client. No Playwright, no Selenium.

- **Every request the page makes is checked**, not just the first address: https to a listed host with public addresses, or the one port of a served program. Everything else fails and is listed in `failed_requests`.
- A fresh profile for each run: no saved logins or cookies, deleted when the run ends.
- No downloads, no file pickers, no permission prompts; dialogs are dismissed and recorded.
- Screenshots are written to a folder you choose and passed on as files, never as images fed back to the model.
- Clicks and fills are journaled effects, so a resumed run doesn't click twice.

```text
tool Web { use: browser  hosts: "example.com, *.example.com"  screenshots: "evidence" }
```

📖 [Module](../src/tools/extras/ai-agent4j-tools-browser/README.md)

---

## 🗂️ Work with data and files

### 📁 `file`

**A scratchpad an agent can't escape.** Reads, lists, writes and appends text files in one directory.

- `mode: read | write | readwrite`, and file-name patterns (`allow: "*.md, *.json"`).
- Writes are atomic and appends are serialised, so parallel branches never interleave lines.
- Refuses paths that climb out, links that lead out, hidden files (`.env`), the run's own journal and binary files.
- **There is no delete.**

```text
tool Reports { use: file  root: "reports"  mode: write  allow: "*.md, *.json" }
```

📖 [Reference](../src/tools/ai-agent4j-tools/docs/file.md)

### 🗄️ `sql`

**Let an agent answer questions from your database, and never change it.** Runs read-only queries and looks up the schema.

- **Two layers:** the connection is opened read-only, and each statement is checked: exactly one `SELECT`, `WITH` or `VALUES`, with no writes and none of the functions that read files or change state.
- Values reach the database only through **bound `?` parameters**.
- Row, byte and time caps; results as a table, JSON or CSV.
- Give it a database user that is itself read-only: the checks guard against a mistake, and the account guards against the rest.

```text
tool Db { use: sql  url: env.DB_URL  user: env.DB_USER  password: env.DB_PASSWORD  max_rows: 200  format: json }
```

📖 [Reference](../src/tools/ai-agent4j-tools/docs/sql.md)

### 📄 `documents` *(extra)*

**Start a workflow from the paperwork people send you.** Extracts the text of PDF, DOCX, HTML and plain text files under a folder, with **the page or paragraph each part came from**, so an agent can cite "page 2".

- PDF through Apache PDFBox; DOCX and HTML with the JDK alone.
- Character offsets per page or paragraph: `text[start:end]` is exactly that part.
- Hostile files handled: scratch data in temp files, DOCX unpack size capped, no DTDs or external entities, encrypted PDFs refused with the reason.
- No OCR: a scanned PDF with no text layer gives empty pages, and says so.

```text
tool Docs { use: documents  root: "inbox"  max_chars: 200000 }
```

📖 [Module](../src/tools/extras/ai-agent4j-tools-documents/README.md)

### 🧮 `compute`

**Stop asking a language model to do arithmetic.** Exact calculation, dates, values out of JSON and statistics over CSV, from the arguments alone.

- **Exact decimals:** `0.1 + 0.2` is `0.3`, never `0.30000000000000004`. A division that doesn't end is rounded to 34 significant digits and says so.
- Actions: `calc`, `date` (add, between, weekday, today), `json` (pick a value by path) and `csv` (count, sum, mean, min, max, optionally grouped).
- **Deterministic:** `today` reads the run's clock, so tests with a fixed clock get a fixed date and a resumed run replays the same answer.
- Reaches nothing and changes nothing, so there is nothing for the audit to worry about.

```text
use Calc(action = "calc", expression = "{net} * 1.18") -> gross
```

- A PDF's **hidden text** (white, tiny, invisible or off the page), where prompts for AI reviewers have been put, is listed apart in `hidden`; from Java, `Documents.pdf(bytes, limits).hidden()`.

📖 [Reference](../src/tools/ai-agent4j-tools/docs/compute.md)

### ✅ `verify`

**Turn "it looks fine" into a number you can gate on.** Reads a JUnit XML test report, or checks a JSON document against a JSON Schema, and returns one typed record: `status`, `total`, `passed`, `failed`, `errors`, `skipped` and the failing items.

- **A report it can't read is a failure, never a pass**, so a gate on `failed > 0` never lets through something it couldn't look at.
- A schema with a keyword it doesn't check is refused as a whole, because a check that skipped a rule would pass what it never looked at.
- Counts are taken test by test; a report with a `DOCTYPE` is refused.
- Gives an evaluation a typed result to score instead of text. It never runs a program.

```text
use Check(format = "junit", source = "test-report.xml") -> result
alt (result.failed > 0) { halt "{result.failed} tests failed" }
```

📖 [Reference](../src/tools/ai-agent4j-tools/docs/verify.md)

### 📰 `feed`

**Public news, papers and release notes, with no Java.** Reads one RSS or Atom feed whose address the script gives and returns its newest items as plain text.

- RSS 2.0, RSS 1.0 (arXiv) and Atom; `title`, `link`, `published` and `text` per item.
- Through the guarded HTTP layer to that host only, with a size cap; a feed that declares a document type is refused.
- What it returns is written by someone else: the audit counts it as untrusted content. Screen it with `scan` and `rules: injection` before an agent reads it.

```text
use News() -> feed
delegate "Summarise these headlines: {feed.items}" to Writer -> digest
```

📖 [Reference](../src/tools/ai-agent4j-tools/docs/feed.md)

### 🕵️ `scan`

**A gate before anything is sent or published.** Finds credentials and personal data in text or files, and says **where, never what**.

- Secret rules for known shapes (private keys, AWS, GitHub, Slack and Google keys, JWTs, `password = ...`) plus a high-entropy detector that doesn't flag a hex hash.
- Personal data: email, phone, SSN, credit card, IP address and URL, as you choose.
- With `rules: injection`, prompt injection in text an agent is about to read: hidden Unicode text, "ignore previous instructions", chat-model control tokens, instructions hidden in HTML, markdown images that carry data out, and base64 that decodes to one of those.
- **The matched text appears nowhere**, not in the result, journal, trace or an error, so a secret it finds never reaches a model's context.
- Versioned rules (`rules_version`), so a finding is reproducible. A net, not a proof: a clean result means nothing the rules know was found.

```text
use Scan(text = draft) -> found
alt (found.count > 0) { halt "The draft holds secrets or personal details; not sent." }
```

📖 [Reference](../src/tools/ai-agent4j-tools/docs/scan.md)

---

## 💻 Build and run code

### 🛠️ `workspace`

**Edit, check, try again.** A directory an agent reads and edits: a report it revises, a configuration it changes, code it fixes.

- **Exact edits:** `patch` takes `{old, new}` pairs; each `old` must appear exactly once, and all edits apply or none do. An optional `version` hash catches a file that changed underneath.
- **Search:** `find` by glob, `grep` by text or regex, with context lines.
- **Snapshots:** `snapshot`, `restore` and `diff`, so a script can retry from a clean state (pair it with `rewind`).
- **Protected paths** (`protect: "tests/**"`) are read only through every action: a model can't edit the test that judges it.
- Never follows a link, never writes `.git`, never reads `.env*`, `*.pem`, `*.key` or `id_*`.

```text
tool Code { use: workspace  root: "project"  allow: "**"  mode: readwrite  protect: "tests/**" }
```

📖 [Reference](../src/tools/ai-agent4j-tools/docs/workspace.md)

### 📦 `sandbox`

**Let a model run code without trusting it.** Runs a program from an allow-list, as a name and an argument list (no shell), on a workspace's files and nothing else of the machine.

- **Isolation is declared, with no default:** `container` (Docker or Podman; read-only root, every capability dropped, the workspace the only mount), `process` (for your own machine, flagged by the audit) or `vm` (a backend you plug in). It never silently falls back to a weaker one.
- **Network off by default.** `network: allow` with `hosts:` goes through an egress proxy that tunnels only to the listed hosts and refuses internal, loopback and metadata addresses.
- Limits on time, memory, processes, `/tmp` size and output (the start and end are kept, and the cut is counted).
- `serve` keeps a program running (a web app, say) so [`http`](#-http) or [`browser`](#-browser) can check it. It stops at its deadline, and after a crash.
- Protected paths are mounted read only, so tests can't be edited to pass.

```text
tool Tests { use: sandbox  workspace: Code  isolation: container  image: "python:3.12-slim"  allow: "python3"  timeout: "5m" }
```

📖 [Reference](../src/tools/ai-agent4j-tools/docs/sandbox.md) · [Threat model](security/sandbox.md)

### 🎛️ `command`

**Let a model fill the blanks of a command you wrote.** The command line is yours: `run: "convert {input} -resize {percent}% {output}"`, with a type for each hole (`path in`, `path out`, `int 1..400`, `number`, `enum`, `string`, `bool`). Each value is filled inside one argument and never split or interpreted, so there is nothing to inject into, and a path cannot leave the workspace.

- **Isolation is required:** `container` (with an image) or `process`, which the audit flags. There is no `none`.
- **Typed output:** `text`, `json` (checked) or `lines`; a non-zero exit is a failure unless `ok_exit` lists it.
- A command always counts as changing something: it is journaled, runs once on a resume, and expects `approve:`.
- `weave connect command` drafts the template from a program's `--help` text with a model, then runs it against your own samples before writing anything.

```text
tool Resize { use: command  isolation: container  image: "dpokidov/imagemagick:7"  workspace: Photos  run: "convert {input} -resize {percent}% {output}"  param.input: "path in"  param.output: "path out"  param.percent: "int 1..400" }
```

📖 [Reference](../src/tools/ai-agent4j-tools/docs/command.md) · [Securing integrations](security/integrations.md)

### 🖥️ `shell`

**A handful of safe commands.** Runs named programs, directly, with the arguments the agent gives.

- An **allow-list of program names**, never a path, and **no shell**: quoting, `;`, `|`, `>`, `$( )` and wildcards mean nothing.
- A cleared environment (only `PATH`, `LANG` and `TZ`, plus what you pass), output caps, and the whole process tree killed on a timeout.
- Interpreters and anything that runs other programs (`sh`, `bash`, `python`, `env`, `xargs`, `sed`, `ssh`, ...) are refused in the allow-list unless you say otherwise.
- A person must approve its calls, or the script says `unattended: true`.
- For anything beyond `df`, `du` and `ls`, prefer the [`sandbox`](#-sandbox).

```text
tool Ops { use: shell  allow: "df, du, ls"  timeout: 30s }
```

📖 [Reference](../src/tools/ai-agent4j-tools/docs/shell.md)

### 🌿 `git` *(extra)*

**Let a coding agent hand over its work as commits.** `status`, `diff`, `log`, `branches`, `branch`, `commit`, and a `push` only where you allow it, on a workspace's repository, run through the sandbox.

- **A repository's configuration runs nothing:** hooks, fsmonitor, the pager, the editor, external diffs and text conversion are all switched off, and a repository whose config defines a driver, a credential helper or a URL rewrite is refused before git runs.
- **A push goes only where the script says:** `push_url:` and `push_branches:` (for example `agent/*`) are yours. Git is given that URL, so a rewritten `.git/config` can't redirect the commits or the token.
- Never forced, a token never on a command line, and a commit, branch or push is a journaled effect, so a resumed run doesn't push again.

```text
tool Repo { use: git  workspace: Code  isolation: container  image: "alpine/git:2.47.2"  push: true  push_branches: "agent/*" }
```

📖 [Module](../src/tools/extras/ai-agent4j-tools-git/README.md)

---

## 🔌 Connect to anything

When there is no purpose-built tool, connect the one that already exists.

### 🔌 `openapi`

**Give an agent exactly the operations of an API that you chose, without writing tool code.** One declared tool is one operation of an OpenAPI 3 description, with its own effect, its own approval and its own audit entry, typed from the description. The model never writes a path or a method.

- **Written for you:** `weave connect openapi spec.json --read-only --write main.loom` lists the operations, proposes each effect (a `GET` reads, anything else changes), shows the change and writes the tools with a `pin:` that notices a changed signature.
- **The same guarded layer as `http`:** address rules (the spec's `servers` entry is not trusted), a timeout, retries that know "never sent" from "may have been delivered", a size cap, optional paging of a read (`paginate:`) and `save_dir:` for an answer too long or not text.
- **Acts as the person who runs the workflow:** `auth_value: invoker.token`, asked for on every request; a `401` asks again once, then fails as `credential_rejected`. Never stored, refreshed or logged by llm4j.
- A tool with no `operation:` still exposes the whole API, as before; `weave audit` reports it (LA34) and it ends at the next major version.

```text
tool Pet_get { use: openapi  spec: "specs/petstore.json"  operation: "getPetById"  effect: reads  pin: "sha256-0123456789abcdef" }
tool Pet_add { use: openapi  spec: "specs/petstore.json"  operation: "addPet"  effect: changes }
```

📖 [Module README](../src/tools/extras/ai-agent4j-tools-openapi/README.md) · [Loom guide: openapi](../src/loom/ai-agent4j-loom/LOOM_GUIDE.md#openapi) · [Securing integrations](security/integrations.md) (the core `OpenAPITool` was removed in 6.3.0; how to move: [OpenAPI Tool](../src/ai-agent4j/wiki/OpenAPI-Tool.md#moving-from-the-old-core-classes))

### 🧩 `mcp`

**Borrow from a growing ecosystem, without running it with your permissions.** A native Model Context Protocol client turns any MCP server into tools: over stdio (a program), or remote over Streamable HTTP, in both protocol eras.

- **Say how it is isolated:** `isolation: container` (no capabilities, a read-only file system, the workspace the only mount, no network unless `network: open`), `process` (a scrubbed environment and a captured error stream) or `none`; with no line it runs as it always did, and the audit reports it (LA31).
- **A server's annotations are untrusted.** They are only a proposal of each tool's effect: `weave connect mcp` shows them, you approve, and the `effects:` and a `pin:` go into the block. `weave connect mcp <script> --refresh --check` notices a changed tool list.
- **Remote servers** take `url:` and `auth: invoker.NAME` (the caller's token on every request, with `list_auth:` to list the tools at start).
- A server's tools get `approve:` and the policy checks like any other tool; a result that says `isError` is a failure.
- Not covered: where a server's package came from (a server started with `npx` downloads and runs one). See [Securing integrations](security/integrations.md).

```text
mcp Files { transport: "stdio"  cmd: "npx"  args: ["-y", "@modelcontextprotocol/server-filesystem", "data"]  isolation: container  image: "node:22"  workspace: "data"  effects: { read_file: reads, write_file: changes } }
agent Clerk { model: "gemini-2.5-flash"  system: "Use the file tools to answer."  mcp_servers: [Files] }
```

📖 [MCP Integration](../src/ai-agent4j/wiki/MCP-Integration.md) · [Loom guide: mcp](../src/loom/ai-agent4j-loom/LOOM_GUIDE.md#mcp-servers-mcp) · [Tutorial: MCP servers](tutorial/06-tools-and-tasks.md#mcp-servers)

### 🧰 Your own class

Anything else is a Java class implementing `Tool`, brought in with `use: class` and an `effect:` the audit can rely on. See [Creating Custom Tools](../src/ai-agent4j/wiki/Creating-Custom-Tools.md) and [Writing a tool](../src/tools/ai-agent4j-tools/docs/writing-a-tool.md).

---

## 🧭 Which tool for which job?

| I want an agent to... | Use |
|---|---|
| Notify a channel | 📣 `webhook` |
| Email a customer, safely | 📧 `email` (start with `outbox:`) |
| Talk to a SaaS API | 🌐 `http` for a few calls, 🔌 `openapi` for the operations you choose |
| Let it run one exact command with a few typed inputs | 🎛️ `command` |
| Use a ready-made integration someone else wrote | 🧩 `mcp` |
| Research the web | 🔎 `search`, then 🧭 `browser` for pages that need scripts |
| Read invoices, contracts or reports | 📄 `documents` |
| Answer questions from a database | 🗄️ `sql` |
| Add up, convert or count exactly | 🧮 `compute` |
| Keep notes or write a report | 📁 `file` |
| Fix code until the tests pass | 🛠️ `workspace` + 📦 `sandbox` + ✅ `verify`, then 🌿 `git` |
| Check a web app it has just built | 📦 `sandbox` (`serve`) + 🧭 `browser` or 🌐 `http` (`reaches:`) |
| Make sure nothing leaks before it sends | 🕵️ `scan` before 📣 `webhook` or 📧 `email` |
| Validate a model's structured output | ✅ `verify` (`format: schema`) |

## ➕ Adding the tools to a project

The eleven light tools are one artifact:

```xml
<dependency>
    <groupId>io.github.srijithunni7182</groupId>
    <artifactId>ai-agent4j-tools</artifactId>
    <version>6.2.0</version>
</dependency>
```

Each extra is its own artifact: `ai-agent4j-tools-search`, `ai-agent4j-tools-documents`, `ai-agent4j-tools-git` and `ai-agent4j-tools-browser`, so you pay for a dependency only when you want its tool. The module READMEs give the details, including the `--classes` jar to put on `weave`'s command line.

From Loom, a script needs no Java: `tool Name { use: <kind> ... }`. From Java, each kind has a `*Kind` class (`new HttpKind().create(name, options, baseDir)`) and a `check(options, baseDir)` that says what is wrong with the options without touching the network or the files.

## 🧱 Also built into the core

`ai-agent4j` carries simple tools of its own, with nothing extra to install. In Loom the first group works by name with no declaration.

| Tool | What it does |
|---|---|
| `calculator` | Basic arithmetic. For exact decimals use [`compute`](#-compute) |
| `datetime`, `current_time` | The date and time, on the run's clock |
| `web_search` / `duckduckgo` | Web search with no key; cached, with a fallback. Results are untrusted text |
| `serpapi`, `google_search` | Web search through SerpApi or Google Programmable Search, with your key |
| `translate`, `transliterate`, `detect_language`, `speak`, `transcribe` | Language and voice tools (with `SARVAM_API_KEY`) |
| `knowledge_graph`, `skill_registry` | A graph store an agent reads and writes, and a registry of skills it can load |

See the [Loom guide](../src/loom/ai-agent4j-loom/LOOM_GUIDE.md#tools-knowledge-and-approvals) for every `use:` kind and its options.

## 📚 Go deeper

- [Ready-made tools: full reference](../src/tools/ai-agent4j-tools/docs/README.md): concepts, one page per tool
- [Safety model](../src/tools/ai-agent4j-tools/docs/safety.md): what each tool defends against, and what it does not
- [Writing a tool](../src/tools/ai-agent4j-tools/docs/writing-a-tool.md): add your own on the same contracts
- [The tool modules](../src/tools/README.md) and the [extras](../src/tools/extras/README.md)
- [Sandbox threat model](security/sandbox.md) and [`weave audit` rules](security/weave-audit.md)
- [Tutorial chapter 16: files, checks and running code](tutorial/16-files-checks-and-code.md)
