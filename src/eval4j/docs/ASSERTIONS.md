# Fluent assertions & pass rates

Deterministic, free checks on agent runs (tools, order, iterations, tokens, JSON shape), plus pass-rate aggregation for noisy suites.

[← eval4j README](../README.md) · [All docs](README.md)

---

## Fluent assertions — `AgentAssertions` / `LlmResponseAssertions`

`AgentResultAssert` (via `AgentAssertions.assertThat(AgentResult)`) is a standard AssertJ custom
assertion — it extends `AbstractObjectAssert`, so it chains with every AssertJ method you already
know (`.isNotNull()`, `.satisfies(...)`, `.is(Condition)`), plus these eval4j-specific methods:

| Method | Checks |
|---|---|
| `hasFinalAnswerContaining(String)` | Final answer contains a substring (case-insensitive) |
| `hasFinalAnswerMatching(Pattern)` | Final answer matches a regex |
| `usesTool(String)` | The tool was **attempted** at some point (case-insensitive) — see the warning below |
| `usesToolSuccessfully(String)` | The tool actually **executed** (`StepOutcome.EXECUTED`), not just attempted |
| `hadActionRejected(String)` | A human reviewer rejected an attempted call via Human-in-the-Loop approval |
| `hasStepOutcome(String, AgentResult.StepOutcome)` | Some call to the tool has exactly the given outcome |
| `usesToolsExactly(String...)` | Exactly this sequence of tools, in this order, no more |
| `usesToolsInOrder(String...)` | These tools were called in this relative order — other tool calls may happen in between (an ordered-subsequence check, useful for trajectory testing when extra steps are allowed) |
| `usesToolWithArgument(String, String, Object)` | Some call to the tool had the given argument key/value |
| `extractingToolArgument(String, String)` | AssertJ `ListAssert` of that argument's value across every call to the tool |
| `hasToolArgumentTotalPerGroupAtMost(String, String, String, double)` | For each value of a grouping argument (such as an order id), the amounts of the tool's **executed** calls add up to at most a limit. Catches a limit that a per-call check misses: two refunds of 70 on one order. A call with no numeric amount or no group value fails the check |
| `usesNoTools()` | No tools were called |
| `isConfidentAbove(double)` | `AgentResult.getConfidence()` exceeds a threshold |
| `completedSuccessfully()` | The agent produced a final answer without hitting max iterations |
| `followedProtocol()` | The model's raw output parsed as the expected format on every iteration — stricter than `completedSuccessfully()`, which still passes when the model ignored the protocol and its whole raw output got treated as the final answer |
| `completesWithinIterations(int)` | Iteration budget (an "efficiency" check) |
| `usesFewerTokensThan(int)` | `AgentResult.getUsage().getTotalTokens()` is under a budget |
| `hasRedundantActionCountAtMost(int)` | Looping/dithering budget — repeated identical action+input pairs |
| `hasValidJson(Class<?>)` | Final answer parses as the given JSON shape |
| `hasCitations()` / `citesAtLeast(int)` | A grounded run's sources (`AgentResult.getCitations()`, de-duplicated by URL) number at least one / at least `n` |
| `citesDomain(String)` | Some source is on the domain: its host is that domain or a subdomain (`www.who.int` counts for `who.int`; `notwho.int` and a path that mentions the domain do not) |
| `citesOnlyFrom(String...)` | There is at least one source and **every** one is on one of the domains (a run that cited nothing fails: "only from" is not satisfied by saying nothing) |
| `usedSearches(int)` | The run's model calls ran at most this many web searches, as the vendors reported them (the run's statistics) |

> **`usesTool` only means the model *requested* that action — not that it ran.** `ReActAgent`
> records a step whenever the model asks for an action, including one that named an unknown tool,
> was blocked as a repeated/looping call, or — notably for a Human-in-the-Loop workflow — one a
> human reviewer **rejected**. A rejected `send_email` call still satisfies `usesTool("send_email")`.
> If success (or rejection specifically) is what you're checking, use `usesToolSuccessfully`/
> `hadActionRejected`/`hasStepOutcome` instead.

`LlmResponseAssertions.assertThat(LLMResponse)` mirrors this for a single raw LLM call (not behind
a `ReActAgent`) — `hasContentContaining`, `hasFinishReason`, `usesFewerTokensThan` (reads
`LLMResponse.TokenUsage`, the natural place for a token-budget check since a `ReActAgent` run can
span several underlying LLM calls with no single aggregate total), `hasValidJson`, and the same five citation checks on `LLMResponse.getCitations()` / `getSearches()` (there, `usedSearches` fails when the vendor reported no count: an unknown number is not "at most" anything). The citation checks are deterministic and cost nothing; they appear in the report under the *Grounding* dimension.

`ConversationAssertions.assertThat(List<AgentResult>)` gives you `hasTurnCount`,
`allCompletedSuccessfully`, and `.turn(index)` (returns an `AgentResultAssert` for that turn) for
multi-turn conversations.


## Pass-rate aggregation — `PassRate`

Judge-based metrics are noisy enough that requiring *every* case in a 50-row dataset to pass is
usually the wrong bar. `PassRate` turns thrown `AssertionError`s into counted outcomes instead of
propagating them, then asserts on the aggregate:

```java
PassRate passRate = new PassRate();
for (Scenario scenario : scenarios) {
    AgentResult result = agent.run(scenario.input());
    passRate.record(() -> assertThat(result).hasFinalAnswerContaining(scenario.expected()));
}
passRate.requireAtLeast(0.9);
```

It works with any assertion that throws a plain `AssertionError` — eval4j's, AssertJ's, or vanilla
JUnit's — so it has no dependency on the rest of eval4j.
