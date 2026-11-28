package io.github.llm4j.examples.tinker;

/** Something that can be talked to: Tinker, or a fake in a test. */
interface Robot {

    /** Answers one thing a person said. */
    Tinker.Reply talk(String said);

    /** Records one episode of the Orbit Report. */
    Tinker.Reply radio();
}
