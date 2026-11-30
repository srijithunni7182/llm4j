# Example applications

[← Back to the README](../README.md)

## See it built

The best argument for a stack is what people build with it. Every app below lives in this repo and runs.

### ⚡ [GetViral](../src/examples/getviral/): the flagship

**One idea in; a ready-to-post pack for X, Instagram Reels and YouTube out.** Twelve agents, one Loom
workflow, every module in the repo.

- A Researcher cites every fact it finds.
- A Showrunner writes each specialist's prompt, live.
- An ArtDirector and a VideoEditor produce real images and a real MP4.
- An eval4j quality gate sends failing work back until every platform passes.
- Human approval comes before anything is published.

It runs as a multi-user website on Cloud Run, and on a laptop with one command, **with no API key
needed**.
👉 [Get viral](../src/examples/getviral/README.md)

### 📈 [BusinessDrive](../src/apps/businessdrive/): an application, not a sample

**The "getting clients" lane, under governance.** BusinessDrive reads a product's own GitHub repository, website,
Facebook page and Instagram account, and keeps announcing its features on LinkedIn, X, a Facebook page and a blog.
It emails opted-in contacts and approved prospects, and traces every lead back to the channel and feature that
brought it.

- Only features the sources state are announced: their evidence is checked in code.
- Every text passes the brand, claims and conduct policies that compliance owns.
- Each channel earns the right to post without asking.
- Every email is approved, with consent records and a one-click unsubscribe.
- It runs on a monthly credit allowance.

A console built to its v3 design (a field of live tiles), an audit log and a switch that stops every send. Runs with no API key.
👉 [BusinessDrive](../src/apps/businessdrive/README.md)

| | |
|---|---|
| 🚀 **[Hexamind Hub](../src/examples/hexamind-hub/README.md)** | A digital boardroom. Six agents with distinct personalities, including a cynical skeptic and a creative thinker, debate your problem live over WebSockets and reach consensus. |
| 🏭 **[Nirmaan Yantra](../src/examples/nirmaan-yantra/README.md)** | An autonomous software factory: spec → tests → code → QA → release, from a one-line prompt. It fixes its own build errors and detects dead ends. |
| 🔎 **[Grounded research](../src/examples/grounded-research/README.md)** | A researcher that searches the web (`grounding: web`) and a writer that gets its notes and its sources, with search budgets and the audit rule that treats it as reading untrusted content. |
| 🔀 **[Switching providers](../src/examples/provider-switching/README.md)** | The same question asked of OpenAI, xAI, Kimi, Qwen or Perplexity by changing the model name, with a fallback chain. |
| 🐈 **[Kingini](../src/examples/kingini/README.md)** | A voice-first companion for children: a whimsical Kerala cat who talks in Malayalam, built on Sarvam speech-to-text, LLM and text-to-speech. |
| 🎫 **[Ticket triage](../src/examples/ticket-triage/README.md)** | Routes a support message with a classifier (`intentclassify`, on Jev or any chat model) and writes a reply only where a machine may; doubtful or urgent cases go to a person. |
| 🤝 **[A2A starter](../src/examples/a2a-starter/README.md)** | The code around llm4j's A2A support that you provide: a transport, a channel, a serving route, a runner per caller and a task store. It compiles and need not run. |
| 🧾 **[Expense Desk](../src/examples/expense-desk/README.md)** | A web application where a model reads an expense claim, Java policy decides, a person approves the larger payouts and a journaled task pays exactly once. A Loom workflow on a `LoomHost` with the graph and the security audit on the page; runs with no API key. |
| 🤖 **[Tinker, a talking robot](../src/examples/tinker-robot/README.md)** | A 3D robot (three.js) with a lip-synced face that answers out loud. A `ReActAgent` on Grok senses the world through free public APIs (the ISS, weather, earthquakes, launches, space news, Wikipedia, jokes) and an MCP server, and speaks through xAI's voice behind llm4j's `TextToSpeechProvider`. Needs `XAI_API_KEY`. |
| 🌦️ **[Injection Weather](../src/examples/injection-weather/README.md)** | A daily report on the prompt injection hidden in public feeds and new arXiv papers (including white-text prompts in PDFs), and on which models obey it: each flagged item is reviewed with and without its hidden text and scored in code, with five known papers as positive controls. A scheduled Loom workflow with Java tasks; needs `XAI_API_KEY`. |
| 📧 **[Gmail MCP App](../src/examples/gmail-mcp-app/)** | Agents that read, draft and send email through the Model Context Protocol, with human approval before anything is sent. |

