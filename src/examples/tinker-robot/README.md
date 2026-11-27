# Tinker: a talking robot on llm4j

Tinker is a small, slightly theatrical robot with one big eye-screen and a speaker grille for a
mouth. Ask it something, by typing or out loud, and it checks its instruments, thinks, and
answers in a real voice while its face shows how it feels and its mouth moves with the sound.

It cannot see out of a window, so it senses the world through free public APIs: it tracks the
International Space Station (which it calls "Izzy"), feels earthquakes as a tickle in its
gyroscope, watches for rocket launches, and reads open-source code over MCP. It remembers the
conversation, so "is it day or night up there?" follows on from "where is Izzy?".

```
you ──▶ browser (speech recognition or text) ──▶ TinkerServer (JDK HttpServer)
                                                     │
                                       Tinker: ReActAgent on Grok (llm4j)
                       ┌───────────────┬─────────────┼──────────────┬─────────────────────┐
                 8 senses (Tools)  conversation   persona       XaiVoice (TextToSpeechProvider)
                 ISS · weather ·   memory         and mood tags  └─▶ MP3
                 quakes · launches ·                                    │
                 news · Wikipedia · jokes ·                             ▼
                 DeepWiki over MCP                   face: eyes follow the mood, mouth follows the audio
```

## Run it

You need Java 17, Maven and an xAI key in `XAI_API_KEY`. Install the core library once from the
repository root (`mvn -pl src/ai-agent4j -am -DskipTests install`), then:

```bash
./run.sh                                   # the face at http://127.0.0.1:8787/
./run.sh chat                              # talk in the terminal; replies saved in tinker-out/
./run.sh say "Where is Izzy right now?"    # one spoken answer, saved as tinker-reply.mp3
./run.sh radio                             # record "Tinker's Orbit Report", a one-minute bulletin
```

Options: `--voice eve` (xAI voices include `rex`, the default, `eve`, `ara`, `leo`, `atlas`),
`--model grok-4.3`, `--port 9000`, `--out file.mp3`, and `--mute` to skip the voice.

In the browser, **🎙 Talk** uses the browser's own speech recognition (Chrome, Edge and Safari
have it), so you can talk to Tinker out loud. **📻 Orbit Report** records a bulletin with real
data: where the ISS is, the strongest earthquake of the day, the next launch, a headline and a
joke.

## What it uses from llm4j

| Piece | llm4j | Where |
|---|---|---|
| The brain | `ReActAgent` with `instructions` (the persona), `conversationHistory`, `maxIterations` | `Main.build`, `Tinker` |
| Grok | `OpenAiCompatibleProvider.xai(LLMConfig)` behind `DefaultLLMClient` | `Main.build` |
| The key | `SecretRef.of(EnvSecretStore.system(), "XAI_API_KEY")`, resolved per call with `resolveFor("api.x.ai")` | `Main`, `XaiVoice` |
| The voice | a `TextToSpeechProvider` for xAI's `/v1/tts`, used through `ReActAgent.speak()` | `XaiVoice` |
| The senses | one `Tool` each, with a `ToolSchema` | `Senses`, `Sense` |
| MCP | `McpClient` over `McpHttpTransport` (streamable HTTP) wrapped by `McpToolAdapter` | `CodeOracle` |

## The senses

| Tool | Instrument | Free API |
|---|---|---|
| `where_is_the_iss` | ISS tracker | api.wheretheiss.at |
| `weather` | weather vane (also sunrise, sunset, moon) | wttr.in |
| `earthquakes` | seismograph | USGS earthquake feed |
| `rocket_launches` | launch radar | Launch Library 2 (thespacedevs) |
| `space_news` | news antenna | Spaceflight News API |
| `wikipedia` | encyclopedia chip | Wikipedia REST API |
| `dad_joke` | joke module | icanhazdadjoke |
| `ask_about_open_source_code` | code oracle | DeepWiki MCP server (`ask_wiki_question` only) |

None of them needs a key. The free services have rate limits; when one says no, Tinker says so
rather than inventing a reading.

## How the face works

Tinker's body is a three.js scene (loaded from jsDelivr, so the browser needs internet): a
clearcoat shell and brushed-metal trim lit by a room environment map, with soft shadows. Its
eyes are an LED panel drawn on a canvas every frame and shown through a glossy black visor.

The model starts every answer with a mood tag such as `[excited]`. `Mood.Spoken` takes the tag
off, so the voice never reads it, and the page sets the face from it: smiling arcs for happy, wide
yellow eyes for surprised, drooping lids and a lowered head for sad, eyes glancing up while
thinking, a bounce when excited. The mouth is nine glowing bars behind the speaker grille,
driven by a Web Audio `AnalyserNode` on the MP3 as it plays, so the lip-sync follows the real
voice; the ear rings brighten with the loudness. The antenna turns red and pulses while it
thinks, the head follows your pointer or finger, and it blinks and glances around on its own.
With reduced motion turned on, it holds still.

## Security

- **Outbound calls are fenced in code, not in the prompt.** `PolicedWeb` allows HTTPS only, to a
  fixed list of hosts, with no redirects, a timeout on every call and a cap on every reply. The
  model chooses a city or a search term, never a host, and arguments are trimmed, bounded and
  URL-encoded.
- **Readings are data.** The persona tells the model that text inside a reading is not an
  instruction, and the MCP tool's description is written here rather than taken from the server.
  The code oracle checks that `repoName` looks like `owner/name` before anything is sent.
- **The key** is a `SecretRef`, resolved per request for `api.x.ai`; errors name the secret,
  never its value.
- **The server binds to 127.0.0.1** by default, since whoever reaches it spends your API credit,
  and requests are capped at 8 KB.

## Tests

```bash
mvn test
```

The tests need no network and no key: a fake `Web` answers for the APIs. They cover each sense's
parsing, the mood tags, the voice request (and that an error never carries the key), the host
allow-list (`PolicedWebTest` fails if the check is removed), the server's routes and limits, and
the command line.
