# BusinessDrive: harness design

Version 1, 2026-11-29. Decided by the product owner (the choices in section 7 and the open questions in section
10 are theirs). Built from this record; the build is `businessdrive.loom` and the Java under `src/main/java`.

## 1. The job

- **In:** a workspace: the product's own sources (GitHub, website, Facebook page, Instagram account), its
  channels, its opted-in contacts, its people, its allowance.
- **Out:** posts on LinkedIn, X, a Facebook page and a blog; a newsletter to opted-in contacts; one-to-one first
  emails to prospects; tracked links, leads attributed to channel and feature; a weekly report and credit alerts
  to the owner.
- **Length of a run:** about a minute of work. A run waits for people (hours to days) holding no thread; it is
  unattended between approvals.
- **Cannot be undone:** a published post (it can be deleted, but people may have seen it), an email sent.
- **Shape:** a fixed pipeline per run, run on a schedule, with earned autonomy on one decision (whether a post
  needs a person). A router or a planner is not needed: the channels and the order are known, so code lists them
  (`PlanPosts`). The prospect scout is the one open loop (search and read), bounded and kept away from any effect.

## 2. Done, and who checks it

| Exit | Criterion | Checked by | Result the caller reads |
|---|---|---|---|
| Succeeded | every planned post was published, declined or refused for a stated reason; the newsletter was sent, declined or not due | code (tasks return outcomes; the audit log has every one) | `{status: DONE, feature}` |
| Nothing to do | every feature the sources state was announced in the last 30 days; or no catalog yet (prospects) | code (`PickFeature`, `ProductBrief`) | `NOTHING_NEW`, `NOTHING_TO_SAY` |
| Paused for money | what is left this month is under one run's reserve | code (`CreditCheck`) | `PAUSED_NO_CREDITS`, and the owner is emailed once a month |
| Halted | no source could be read; the extractor failed twice; the scout failed; the report could not be sent | code (`halt`) | the run fails with the reason |
| Stopped by a person | an admin froze the workspace: every send is refused in code and audited | code (`frozen()` in every sending task) | `rejected` outcomes, `REFUSED` audit entries |

Hard requirements:
- Only features the sources state are announced. **Checked by code:** the evidence must appear in the cited source.
- No text leaves without passing Brand, Claims and Conduct. **Judged by a model** (the evaluator), **enforced by
  code** (Loom's exit guard refuses unchecked model text at every task that sends).
- A post fits its channel and carries its tracked link. **Code.**
- Email goes only to confirmed, unsuppressed contacts, with footer and unsubscribe. **Code.**
- Nothing is sent twice. **Code:** journal, idempotency keys and the send log.
- The allowance is never overspent by more than one run's reserve. **Code.**

Judge: the `Compliance` evaluator (`claude-haiku-5-5`), a different model and prompt from the writers
(`claude-sonnet-5-5`). It sees only the rules and the text. Its noise is **not yet measured** (see section 10).

## 3. Boundary

| Agent or tool | Reads | Changes | Sends out | Reach | Untrusted input? | Private data? |
|---|---|---|---|---|---|---|
| ProductFacts (extractor) | the sources' text | nothing | nothing | none | yes | no |
| Copywriter | facts, channel, link | nothing | nothing (code sends) | none | indirectly (facts from sources) | no |
| Editor | one text, the broken rules | nothing | nothing | none | indirectly | no |
| ProspectScout | the web (`web_search`, `ReadPage`) | nothing | nothing | public https pages only | yes | no |
| ProspectList (extractor) | the scout's prose | nothing | nothing | none | yes | no |
| OutreachWriter | one organisation's facts | nothing | nothing (code sends) | none | indirectly | no |
| Compliance (evaluator) | rules and one text | nothing | nothing | none | yes | no |
| Tasks (Java) | ledgers, contacts, sources | ledgers, catalog | posts and email | each adapter only its platform's host | arguments are checked | contacts: only `SelectAudience`, `SendCampaign`, `SendOutreach`, never a model |

- **Locked surfaces:** the policies (`policies/`, owned by compliance), the trust thresholds and ceilings, the
  allowance, the channel list, the recipients, the journal and the audit log. All are code or configuration that
  no agent reaches.
- **Lethal trifecta:** none. The scout reads untrusted content but reaches no private data and cannot send. The
  agents that write never see a contact. `weave audit`: 0 high findings.
- **Secrets:** named in the workspace, kept in the encrypted store, each bound to its one host and resolved per
  request (see the README). The unsubscribe signing key is a secret too.
- **Personal data:** contact addresses never reach a model. A prospect's published business address passes
  through the scout and is checked in code. Approval questions mask emails and URLs.

## 4. Control loop

| Loop, rewind or budget | Maximum | When reached |
|---|---|---|
| Posts per run (`for each slot`) | 8 | the run halts (code made the list, so more is a bug) |
| Prospects per run | 5 | none are contacted; noted |
| Rewrite after a violation | 1 | not published; noted; the run goes on |
| Run budget | 300,000 tokens, 45 calls | the next model call is refused, and that step's `on_failure` runs |
| Per writer step | 20,000 tokens (newsletter, posts), 15,000 (outreach), 80,000 (scout) | that step fails and is skipped |
| Monthly allowance | the workspace's, in money | no run starts below one reserve; the owner is told |
| Provider rate limit | suspend, at most 1 h wait, at most 10 resumes | the run fails |
| First emails to prospects | 10 a week | refused in code |
| Newsletters | 1 a week | `SelectAudience` says none |

Behaviour rules (`businessdrive.inspect`): the same answer 3 times, the same tool call 4 times, 3 failing tool
calls in a row, a scout success rate below 60%, a run paused longer than 24 h.

## 5. State, memory and context

- **Journal:** every step, in `var/businessdrive/runs` (file persistence; use the SQL persistence for several
  instances). Triggers are in the same store.
- **A crash** before the first send replays and continues. Between "about to send" and "sent": the task's effect
  policy is `SKIP` on unknown, so it is never sent again and is reported as "may not have been published". After
  the last send, the run replays to its end.
- **Effects and their keys:** a post is claimed in the send log under the step's idempotency key before it is
  sent. A newsletter is claimed per contact under the step's key. Outreach is claimed per address, forever. A
  notice is claimed per kind and period.
- **Context:** every agent has `transcript: none` and sees only its facts block. Nothing loops long enough to
  need compaction.

## 6. Failure and recovery

| Step | Can fail by | Decision |
|---|---|---|
| ReadSources | a source unreachable | use the others; with none, retry once, then halt |
| ProductFacts | a bad answer | retry once, then halt |
| Copywriter | an error, a budget | skip that post; the run goes on |
| check | violated twice; evaluator unavailable | not published (fail closed); the run goes on |
| Publish | the platform refuses | `rejected`, audited, the run goes on |
| Publish | an unknown outcome | never retried; "may not have been published"; audited as an incident |
| SendCampaign | one recipient refused or unknown | counted and reported; the rest are sent; never re-sent |
| NotifyOwner | no email provider | `rejected`, audited; for "credits exhausted" the run still pauses |
| ProspectScout | an error | halt; nobody is written to |

## 7. People in the loop

| Action | Approver | Channel | If nobody answers |
|---|---|---|---|
| A post, until the channel has earned it, and every 10th after | a `brand_approver` | API (`/approvals`) | the run waits, holding no thread; flagged after 24 h |
| Every newsletter | `compliance` | API | waits |
| Every first email to a prospect | `compliance` | API | waits |
| Stop every send | `admin` | the console's Stop all sends, the API, or a `FROZEN` file in the workspace's data folder | n/a |
| Resume sends | `admin`, with a reason that goes into the ledger | the console or the API | sends stay stopped |

While sends are stopped, no approval is accepted (a decline is), so whatever waited still waits, and after a
resume it still needs its approval: nothing goes out because of the resume itself.

Earned autonomy (the owner's choice, "earn it per channel"): 10 approvals in a row, then the channel acts, with a
spot check every 10th post. One decline returns it to asking from zero. Email always asks. The ceiling per channel
is set by an admin in the workspace file.

## 8. Watching and cost

- **Cost model** (`weave review`, scripted assumptions): a campaign is typically about 28,000 tokens, and capped
  at 300,000; a prospect run about 9,000. Money per run = those tokens at your prices (**Open**: prices). The
  Copywriter is about 83% of a campaign's cost.
- **Trouble:** refusals and unknown outcomes appear as incidents in the overview and the weekly report; the
  `.inspect` rules apply when the run is watched on the live page or Fabric.
- **The console** shows each draft exactly as it will go out before anyone approves it (recorded by
  `PresentDraft`), what each agent is doing and has spent, and every send with its receipt.
- **Kept:** journals and triggers in `var/businessdrive/runs`; each workspace's ledgers and its append-only audit
  log in `var/businessdrive/workspaces/<id>/`.

## 9. Harness test plan

| Fault injected | Expected behaviour | Where | Free? |
|---|---|---|---|
| Credits exhausted | nothing is written; the owner is told | `tests/businessdrive.test.yaml` | yes |
| Notice cannot be sent | the run carries on | same | yes |
| Sources unreadable | halt before any model call | same | yes |
| Extractor fails | halt before anything is written | same | yes |
| Writer fails | that post is skipped | same | yes |
| Rule broken, then fixed | rewritten, checked twice, published | same | yes |
| Rule still broken | not published | same | yes |
| Publish outcome unknown | reported, not repeated | same, and `TasksTest` | yes |
| Decline | nothing is published; the streak goes to zero | same, and `EndToEndTest` | yes |
| Frozen mid-run | no approval accepted while frozen; a decline is; after a resume the item still waits | `EndToEndTest` | yes |
| Wrong role answers | refused | `EndToEndTest`, `DriveServerTest` | yes |
| Model-made feature | dropped | `TasksTest` | yes |
| Unsubscribe while waiting | honoured | `TasksTest` | yes |
| Retried send step | nobody is emailed twice | `TasksTest` | yes |
| Pause and resume | every call is charged once | `EndToEndTest` | yes |
| Free-mail or off-domain prospect | refused | `TasksTest`, `tests/prospects.test.yaml` | yes |
| Too many prospects | none contacted | `tests/prospects.test.yaml` | yes |

Each of the freeze, evidence, consent and free-mail guards was removed once on purpose; the tests went red.

## 10. Open questions and accepted risks

- **Schedule times and time zone** (now Tue and Thu 10:00, Wed 11:00, Mon 08:00 UTC). Decides: the owner.
- **Models** (now `claude-sonnet-5-5` to write, `claude-haiku-5-5` to extract and judge) and **prices**. Decides: the owner.
- **Trust numbers** (10 to earn, a spot check every 10th): defaults chosen in the build. Decides: the owner.
- **The judge's noise:** measure it on the golden cases with `weave eval` (several repetitions) before relying on
  small differences. Decides: compliance, before going live.
- **Golden cases** were drafted by an assistant. Decides: compliance reviews them.
- **Risk:** an evaluator can miss a subtle false claim. It is mitigated by the evidence check in code, the
  approvals while a channel earns trust, and the spot checks.

## 11. For the build

| Section | Feeds |
|---|---|
| 1, 3 | the agents in `businessdrive.loom` |
| 2 | `eval/golden/`, `tests/` |
| 3 | `weave audit` (0 high) |
| 4, 6 | the workflow's bounds and `on_failure` blocks |
| 5 | the journal, the send log, the effect policies |
| 7 | `TrustLedger`, `BusinessDrive.answer`, the API |
| 8 | `businessdrive.inspect`, `Reports` |
| 9 | the test suite |
