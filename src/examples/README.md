# Examples

This directory contains showcase applications and examples demonstrating the capabilities of the ai-agent4j framework.

## Applications

### [getviral](./getviral/) ⚡ — the full-stack showcase
One idea in, a ready-to-post pack for X, Instagram Reels and YouTube out. Twelve agents orchestrated by
Loom, prompts written live by an orchestrator agent, web research with cited sources, tools on free public
REST APIs, local RAG (addons), creator memory (Engram), an eval4j quality gate, generated images and a
rendered Reel, a Showrunner that signs off every artifact, and approval-gated Instagram publishing. A multi-user website that deploys to Cloud Run and
runs locally with `./launch.sh`, with no API key needed.

### [expense-desk](./expense-desk/)
A small web application: a model reads an expense claim, Java policy decides, a person approves the larger payouts and a journaled task pays exactly once. A Loom workflow on a `LoomHost`, served by the JDK's HTTP server, with the workflow's graph and security audit on the page. Runs with `./run.sh` and no API key.

### [job-scout](./job-scout/)
A daily job-application workflow where autonomy is earned, not granted. Once a day it reads the mail, follows the job links, picks the openings worth applying to, builds a resume from a master data set (only facts that are in it) and sends the application. Choosing jobs and sending emails each start supervised, climb a ladder as the ledger of your decisions supports it, and drop back after a mistake. Runs with `./run.sh` and no key, no network and no mail: four weeks of daily runs in about five seconds.

### [a2a-starter](./a2a-starter/)
The code around llm4j's A2A support that you provide: a transport, a channel, a serving route, a runner per caller and a task store, in the JDK only. It compiles and need not run, and it marks every decision that is yours.

### [tinker-robot](./tinker-robot/) 🤖
A talking 3D robot (three.js) with an animated, lip-synced face. A `ReActAgent` on Grok senses the world through eight instruments (the ISS, weather, earthquakes, rocket launches, space news, Wikipedia, jokes, and the DeepWiki MCP server), remembers the conversation, and answers out loud through xAI's voice. It also records a one-minute radio bulletin. Runs with `./run.sh` and `XAI_API_KEY`.

### [injection-weather](./injection-weather/) 🌦️
A daily report on the prompt injection hidden in public feeds and new arXiv papers, and on which models obey it. A scheduled Loom workflow: Java tasks fetch feeds and PDFs (reading the text a person can't see) and screen them with fixed rules, a classifier labels what was found, two Grok reviewers read each flagged paper with and without its hidden prompt, and code scores the difference. Its [`FRAMEWORK_GAPS.md`](./injection-weather/FRAMEWORK_GAPS.md) logs where llm4j fell short while it was built. Runs with `./run.sh` and `XAI_API_KEY`.

### [gmail-mcp-app](./gmail-mcp-app/)
Gmail integration using Model Context Protocol (MCP).

### [hexamind-hub](./hexamind-hub/)
Multi-agent collaboration hub demonstrating advanced agent orchestration patterns.

### [kingini](./kingini/)
Example application showcasing specific ai-agent4j features.

### [nirmaan-yantra](./nirmaan-yantra/)
Construction/building-themed example application.

## Running Examples

Each example application has its own README with specific setup and run instructions. Generally:

```bash
cd <example-name>
mvn clean install
mvn exec:java -Dexec.mainClass=<MainClass>
```

## Contributing Examples

We welcome new examples! When contributing:

1. Create a new directory under `src/examples/`
2. Include a comprehensive README.md
3. Ensure the example is well-documented and runnable
4. Add any necessary dependencies to the example's pom.xml
5. Follow the coding standards in [CONTRIBUTING.md](../../CONTRIBUTING.md)

## Example Structure

Each example should follow this structure:
```
example-name/
├── src/
│   ├── main/java/
│   └── test/java/
├── pom.xml
├── README.md
└── .gitignore
```
