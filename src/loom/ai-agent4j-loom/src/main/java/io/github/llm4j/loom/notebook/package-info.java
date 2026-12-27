/**
 * An agent's notebook: notes it keeps across runs, reads on every call and rewrites itself after a
 * run from its record in the ledger. {@link io.github.llm4j.loom.notebook.Notebook} is the file and
 * its versions, {@link io.github.llm4j.loom.notebook.Meter} the record the agent is shown, and
 * {@link io.github.llm4j.loom.notebook.Reflection} the turn in which it rewrites the notes.
 *
 * <p>The notebook is part of the agent's identity, so earned autonomy treats a changed notebook as
 * a new agent: with {@code when the agent changes: test it on past cases} the new notes keep the
 * agent's rung only as far as a replay of recorded cases earns it, before any case is decided under
 * them.
 */
package io.github.llm4j.loom.notebook;
