# Framework gaps found while building BusinessDrive

What llm4j and Loom did not do, or did in a way that surprised us, while building BusinessDrive. Each entry
says what we needed, what we did instead and what the framework could offer. This is a working list, kept
up to date as the build goes on. Severity: **high** means a wrong result or a security trap; **medium**
means real code had to be written around it; **low** means friction; **fixed** means it is fixed in the
framework on this branch (see `docs/RELEASE_NOTES_6_2_0.md`).

## Approvals

| # | Gap | Severity | Workaround in BusinessDrive | What the framework could offer |
|---|---|---|---|---|
| A1 | An `approve "…"` heading is taken literally: `{slot.channel}` is not filled in. | low | Fixed headings ("Publish this post?"); the approver reads the channel in the arguments below. | Fill `{…}` in approval headings, as `note` and `halt` do. |
| A2 | ~~The approval question masks URLs and email addresses, so the approver never sees the exact text.~~ **Fixed in Loom:** the exact arguments go to the host beside the masked question (`QuestionListener.asked(…, payload)`, `Hints.payload()`, `LoomHost.payload(runId, stepId)`, kept in the run's journal so they survive a restart). | fixed | The console now shows the step's exact arguments from `LoomHost.payload`; `PresentDraft` stays for what the arguments can't show (an email's footer, the evidence, the trust). | — |
| A3 | ~~`QuestionListener` gives the host only the prompt string.~~ Partly fixed with A2: an approval's arguments now come with it. The task's name is still only in the prompt's words. | low | — | Pass the step's name as well. |
| A4 | An approval is yes or no. There is no "send this instead" for `run … approve`, though a policy's `ask person` has it. | medium | No edit in the console; a person declines and the next run writes again. | `approve … editable: text` so an approver may change a text argument, with the change re-checked against the policies and journaled. |
| A6 | Once a host runs its schedules (`startTriggers`), `LoomHost.answer` hands the resume to the trigger store, and the run waits for the runner's next poll. With a 30 s poll, an approval took up to 30 s to act. `TriggerRunner.tick()` is public, but the host does not expose its runner to call it. Found by driving the console, not by any test: the tests run the host without triggers. | medium | A 2 s poll. | Wake the runner at once after an answer (or expose `LoomHost.tickTriggers()`). |
| A5 | No notion of who may answer: roles and assignees are not part of an approval. | medium | The host infers the kind of approval by matching the heading's words (`Approval.Kind.of`) and checks the person's role itself. Fragile if a heading changes. | `approve "…" by: brand_approver`, carried on the question and checked by `LoomHost.answer`. |

## The exit guard and effects

| # | Gap | Severity | Workaround | What the framework could offer |
|---|---|---|---|---|
| E1 | A task that only writes the application's own state (a catalog, a link book) and sends nothing has no fitting effect. `CHANGES` makes it an exit for model text; `NONE` means pure. | medium | `PickFeature`, `ProspectCheck` and `PresentDraft` are declared `READS`, which is not strictly true. | A fourth effect such as `RECORDS` (changes local state, not an exit), or a task flag `exit: false`. |
| E2 | ~~The exit-guard breach (model text passed to a `CHANGES` task) was not caught by `weave check` or `weave test`.~~ **Fixed in Loom:** `weave check` follows model text into the arguments of a `run` of a task that changes things (whose class it can see) and of a `use` of a declared tool that changes things, and `weave test` runs that check at load. BusinessDrive's original bug is now reported at check time: "line 103: run PickFeature in Campaign: a value written by a model (ProductFacts, line 100) is handed to run PickFeature, which changes things, without a check against Brand, Claims, Conduct." | fixed | — | — |
| E3 | Once a script declares policies, every model-written value leaving must pass **every** declared policy. Rules meant for one exit (outreach emails) had to apply to all of them. | medium | Merged the outreach rules into a channel-neutral `conduct` policy checked everywhere. | Scope a policy to exits: `policy Outreach: "outreach" checked by Compliance for SendOutreach`. |

| E4 | A task cannot pause its run until a condition holds (here: "sends have resumed"). It can succeed, fail, be retried or ask a person; only `sleep` and questions suspend. The design wanted approvals to keep working while sends are stopped, with approved sends waiting for the resume. | medium | While sends are stopped, approvals are refused (declines still work), so items keep waiting and need approving after the resume. | A task result such as `TaskResult.defer(until)` or `awaitCondition(key)` that suspends the run durably until the host signals it, the way an answer does. |

## Money and time

| # | Gap | Severity | Workaround | What the framework could offer |
|---|---|---|---|---|
| M1 | Budgets cover one run; refilling budgets go up to `per day`. There is no allowance across runs for a tenant or a month. | medium | `CreditLedger` plus a `CreditCheck` task at the start of each workflow. | `budget { cost: "$150" per month  scope: workspace }` kept in the trigger store, with `when_exhausted: notify`. |
| M2 | ~~A resumed run's `executor.spend()` includes the replayed parts' spend, undocumented.~~ **Fixed in Loom:** documented as the whole run's spend; `HarnessExecutor.spendThisPart()` gives only this part; `RunListener.ended(record, variables, spend)` hands a host both (`RunSpend.run()`, `RunSpend.thisPart()`). | fixed | BusinessDrive charges from the listener's `RunSpend.run()`; the map of executors is gone. | — |
| M3 | ~~`RunListener` gives no spend.~~ **Fixed with M2.** There is still no "this is the final part" flag beyond the record's status. | low | — | — |
| M4 | Schedules bind constant arguments. Several tenants need one `schedule` block each, written into the script. | medium | Only the `default` workspace is scheduled; others start through the API. | A schedule that iterates over a host-supplied list (`for each workspace in host.workspaces`), or schedules registered from Java per tenant. |

## Tools and reading the web

| # | Gap | Severity | Workaround | What the framework could offer |
|---|---|---|---|---|
| T1 | No built-in tool reads one web page; `web_search` returns snippets only. | medium | `ReadPageTool`, a host tool over `HttpSupport` (any public https host). | A `read_page` built-in on the policed HTTP layer, counted as untrusted content by the audit. |
| T2 | A `use: class` tool's effect can't say "reads untrusted content and nothing else": with `effect: reads`, the audit assumed it reaches private data and sends, a false lethal trifecta. | medium | The older `reach: fetches` form. | Let `effect:` combine with explicit legs (`untrusted: yes, private: no, sends: no`), or let the class declare them. |

## Watching runs

| # | Gap | Severity | Workaround | What the framework could offer |
|---|---|---|---|---|
| W1 | The host has no "what is this run doing now". | low | A trace listener that maps each run's last delegate, extract, check or task to a crew member. | `LoomHost.current(runId)` with the step, its kind and its agent. |

## Language and tooling friction

| # | Gap | Severity | Workaround | What the framework could offer |
|---|---|---|---|---|
| L1 | `note` and `list` are keywords and cannot be variable names. The parse error is clear, but it's a surprise. | low | Renamed to `letter` and `scouted`. | List the reserved words in the guide's variable section, and suggest a rename in the error. |
| L2 | `weave test tests/` (a folder as the first argument) fails with "Is a directory"; the folder goes in `--tests`. | low | `weave test script.loom --tests tests`. | Accept a tests folder positionally, or say what to type instead. |
| L3 | Trajectory tests script every task, so effect and guard problems (E2) and the effect of real task logic stay invisible to them. | medium | A separate end-to-end test on a real `LoomHost` with the real tasks and stand-in models. | A `weave test` mode that runs the project's real tasks on scripted models (`real: all`) whatever their declared effect, against fakes the host supplies. |
