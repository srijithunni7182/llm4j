package io.github.llm4j.examples.jobscout;

import io.github.llm4j.loom.runtime.HumanInterface;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;

/**
 * A stand-in for you, so weeks of evidence can build up in seconds. It decides the way the person in the example does,
 * including the rules they never wrote down (no 24x7 on-call, no betting or crypto companies, not five days in the
 * office), it edits an email the way they would (out goes "I hope this email finds you well"), and asked to write one
 * blind, it writes it the way they do. Asked why after an answer, it says why in one line, as a person would. It takes
 * its time over each answer, as a careful reviewer does.
 */
public final class SimulatedYou implements HumanInterface {

    /** How long each answer takes. More than the ladder's 20 seconds, so it counts as a careful review. */
    static final Duration REVIEW = Duration.ofSeconds(45);

    /** How long a line on why takes. */
    static final Duration WHY = Duration.ofSeconds(10);

    private final SimClock clock;
    private final List<String> log = Collections.synchronizedList(new ArrayList<>());

    public SimulatedYou(SimClock clock) {
        this.clock = clock;
    }

    @Override
    public String promptHuman(String message) {
        return promptHuman("", message, Hints.none());
    }

    @Override
    public String promptHuman(String stepId, String message, Hints hints) {
        if (Questions.isWhy(message)) { // asked after the answer is in: one line on why
            clock.advance(WHY);
            String why = why(message);
            log.add("said why: " + why);
            return why;
        }
        clock.advance(REVIEW);
        if (!hints.choices().isEmpty()) {
            Map<String, String> fields = StandInModels.fields(message);
            String choice = String.valueOf(StandInModels.judge(StandInModels.Rules.all(), fields).get("choice"));
            log.add(fields.getOrDefault("company", "?") + ": you said " + choice);
            return choice;
        }
        String proposed = Questions.proposal(message);
        if (proposed == null) { // a blind check: you write it yourself, without seeing the agent's draft
            log.add("wrote the email yourself (a blind check)");
            return StandInModels.email(StandInModels.fields(message), true);
        }
        String edited = edit(proposed);
        log.add(edited.equals(proposed) ? "email accepted as written" : "email edited");
        return edited.equals(proposed) ? "accept" : edited;
    }

    /**
     * What the person says when asked why they decided differently from the agent: the reason they would give out
     * loud, in their own words, and never more than the reason.
     */
    static String why(String question) {
        if (Questions.aboutEmail(question)) {
            return Questions.stopped(question)
                    ? "Not this one."
                    : "I never open with \"" + StandInModels.HOPE + "\", and I write plainly: no \"thrilled\", no exclamation marks.";
        }
        Map<String, String> fields = StandInModels.fields(question);
        Map<String, Object> mine = StandInModels.judge(StandInModels.Rules.all(), fields);
        if ("apply".equals(mine.get("choice"))) return "It's a good fit, and I'd apply.";
        String reason = String.valueOf(mine.get("reasoning"));
        if (reason.contains("on-call")) return "I don't take jobs with a 24x7 on-call rotation any more.";
        if (reason.contains("betting")) return "I won't work for betting or crypto companies.";
        if (reason.contains("office")) return "I'm not going back to five days a week in the office.";
        return reason;
    }

    /** How the person rewrites an email: their own habits, applied every time. */
    static String edit(String email) {
        return email.replace(StandInModels.HOPE + " ", "")
                .replace(StandInModels.THRILLED, "I am applying for the ")
                .replace("!\n", ".\n");
    }

    /** What this stand-in decided since the last call, oldest first, and forgets it. */
    public List<String> drain() {
        synchronized (log) {
            List<String> out = List.copyOf(log);
            log.clear();
            return out;
        }
    }
}
