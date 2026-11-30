package io.github.llm4j.loom.host;

import io.github.llm4j.loom.execution.SpendReport;
import java.util.List;
import java.util.Objects;

/**
 * What a run has spent, told to a {@link RunListener} each time part of the run ends.
 *
 * @param run the whole run so far, earlier parts included: what one uninterrupted run would report
 * @param thisPart only the model calls made since this part started (the first start, or a resume);
 *     add these up across a run's parts to count each call once
 */
public record RunSpend(SpendReport run, SpendReport thisPart) {

    /** Nothing spent: a run that never got as far as calling a model, or a script with no budget. */
    public static final RunSpend NONE = new RunSpend(new SpendReport(List.of()), new SpendReport(List.of()));

    /** Checks both are given. */
    public RunSpend {
        Objects.requireNonNull(run, "run");
        Objects.requireNonNull(thisPart, "thisPart");
    }
}
