package io.github.llm4j.examples.jobscout;

import io.github.llm4j.agent.task.Task;
import io.github.llm4j.agent.task.TaskContext;
import io.github.llm4j.agent.task.TaskResult;
import io.github.llm4j.agent.tool.EffectPolicy;
import java.nio.file.Path;
import java.time.Clock;
import java.util.Objects;

/**
 * Sends one application through the {@link Outbox}. It changes the outside world, so it says so: the runtime journals
 * it, never repeats it when its outcome is unknown, and hands it the same idempotency key on a retry or a resume.
 * Whether it runs at all is decided before it: by you, or by an agent that has earned it.
 */
public final class SendApplication implements Task {

    public static final String NAME = "SendApplication";

    /** The most applications one daily run may send, whoever decided: a cap no decision can lift. */
    public static final int MAX_PER_DAY = 10;

    private final Outbox outbox;

    /** For {@code weave check} and {@code weave test}: an outbox of its own. */
    public SendApplication() {
        this(new FileOutbox(Path.of("var/job-scout/outbox.json"), Clock.systemUTC()));
    }

    public SendApplication(Outbox outbox) {
        this.outbox = Objects.requireNonNull(outbox, "outbox");
    }

    @Override
    public String getName() {
        return NAME;
    }

    @Override
    public String getDescription() {
        return "Sends one job application, once.";
    }

    @Override
    public EffectPolicy policy() {
        return new EffectPolicy(EffectPolicy.OnUnknown.SKIP, true, MAX_PER_DAY);
    }

    @Override
    public TaskResult run(TaskContext context) {
        Outbox.Sent sent = outbox.send(
                context.idempotencyKey(),
                context.requireArg("to", String.class),
                "Application: " + context.requireArg("title", String.class) + " at " + context.requireArg("company", String.class),
                context.requireArg("body", String.class),
                context.requireArg("resume", String.class));
        return TaskResult.value(sent.reference());
    }
}
