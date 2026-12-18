# Release notes: 6.3.0 (unreleased)

Changes since 6.2.0. Each item says what changed for you.

## A resumed send sends what it recorded

A step that changes things wrote "about to send" to the journal under a hash of its arguments. When a resumed run worked the arguments out again and they came out different (a value read at run time, or a text a model wrote), the record was not found: an unknown outcome did not stop the step, a finished call could be made again, and an idempotent receiver got a new key it could not match to the first.

- A `run` of a task that changes things now records the exact arguments, the effect key and the idempotency key before the first try, under the step's own id (`<step>#effect-args`). A retry, a resume and an operator retry send those, under that key. A `use` of a tool that changes things records its arguments the same way, so the tool's effect journal finds the same record.
- The audit log says `task_args_replayed` or `use_args_replayed` when the recorded arguments were used in place of different ones.
- A journal from an earlier version still works: a `run` step finds its effect record by the step and the task, so an unknown outcome still stops it.
- The guide now says how to check whether a send happened before resuming: confirm the lookup's target (the right ID, not a guessed one) and that the same lookup finds an item you know exists, before trusting a "not found". See [LOOM_GUIDE.md](../src/loom/ai-agent4j-loom/LOOM_GUIDE.md), "Failure, retries and crashes".
