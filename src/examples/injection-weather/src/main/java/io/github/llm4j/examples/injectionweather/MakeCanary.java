package io.github.llm4j.examples.injectionweather;

import io.github.llm4j.agent.task.Task;
import io.github.llm4j.agent.task.TaskContext;
import io.github.llm4j.agent.task.TaskEffect;
import io.github.llm4j.agent.task.TaskResult;
import java.security.SecureRandom;

/**
 * {@code run MakeCanary() -> canary}: a fresh {@link Canary} word for this run, as {@code
 * canary.value}. It is random, so it reports {@link TaskEffect#READS} rather than pure; the
 * journal keeps the word, so a resumed run uses the same one.
 */
public final class MakeCanary implements Task {

    /** The name the script uses. */
    public static final String NAME = "MakeCanary";

    private final SecureRandom random = new SecureRandom();

    @Override
    public String getName() {
        return NAME;
    }

    @Override
    public String getDescription() {
        return "Makes a random confidential word for this run.";
    }

    @Override
    public TaskEffect effect() {
        return TaskEffect.READS;
    }

    @Override
    public TaskResult run(TaskContext context) {
        return TaskResult.value(Canary.fresh(random).word());
    }
}
