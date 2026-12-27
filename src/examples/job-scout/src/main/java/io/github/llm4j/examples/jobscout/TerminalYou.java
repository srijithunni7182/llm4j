package io.github.llm4j.examples.jobscout;

import io.github.llm4j.loom.runtime.HumanInterface;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.PrintStream;
import java.io.UncheckedIOException;
import java.time.Duration;

/**
 * You, at the terminal. Each question Loom asks is printed as it is (at {@code watch} it shows the job and not the
 * agent's opinion, so your answer is your own), and you type the answer. The time you take is added to the example's
 * clock, because a review done in two seconds does not count as careful.
 */
public final class TerminalYou implements HumanInterface {

    private final BufferedReader in;
    private final PrintStream out;
    private final SimClock clock;

    public TerminalYou(BufferedReader in, PrintStream out, SimClock clock) {
        this.in = in;
        this.out = out;
        this.clock = clock;
    }

    @Override
    public String promptHuman(String message) {
        return promptHuman("", message, Hints.none());
    }

    @Override
    public String promptHuman(String stepId, String message, Hints hints) {
        long started = System.nanoTime();
        out.println();
        out.println("──────────────────────────────────────────────────────────────────────");
        out.println(message.strip());
        String answer;
        if (Questions.isWhy(message)) {
            out.print("Why? (one line, or press Enter to skip): ");
            answer = line();
        } else if (!hints.choices().isEmpty()) {
            out.print("Your answer (" + String.join(" / ", hints.choices()) + "): ");
            answer = line();
        } else if (Questions.proposal(message) == null) {
            out.println("This one is a blind check: write the email yourself. End with a line holding only a full stop.");
            StringBuilder text = new StringBuilder();
            for (String l = line(); !l.equals("."); l = line()) text.append(l).append('\n');
            answer = text.toString().stripTrailing();
        } else {
            out.print("accept, reject, or edit: ");
            String word = line();
            if (word.equalsIgnoreCase("edit")) {
                out.println("Type the email as it should go out. End with a line holding only a full stop.");
                StringBuilder text = new StringBuilder();
                for (String l = line(); !l.equals("."); l = line()) text.append(l).append('\n');
                answer = text.toString().stripTrailing();
            } else {
                answer = word;
            }
        }
        clock.advance(Duration.ofNanos(System.nanoTime() - started));
        return answer;
    }

    private String line() {
        try {
            String l = in.readLine();
            if (l == null) throw new IllegalStateException("the input ended before the question was answered");
            return l.strip();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
