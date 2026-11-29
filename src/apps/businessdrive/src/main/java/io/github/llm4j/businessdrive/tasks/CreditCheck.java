package io.github.llm4j.businessdrive.tasks;

import io.github.llm4j.agent.task.TaskContext;
import io.github.llm4j.agent.task.TaskEffect;
import io.github.llm4j.agent.task.TaskResult;
import io.github.llm4j.businessdrive.Drive;
import io.github.llm4j.businessdrive.workspace.Workspace;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Set;

/**
 * Whether a workspace may start a run this month. {@code exhausted} when what is left is less than
 * one run's reserve (so the allowance is never overspent by more than nothing), {@code low} when the
 * month's spending has reached the alert share, {@code ok} otherwise. The rule is code; the
 * workflow only acts on the outcome.
 */
public final class CreditCheck extends DriveTask {

    /** The name the script uses. */
    public static final String NAME = "CreditCheck";

    /** For weave: a demo drive of its own. */
    public CreditCheck() {}

    /** Checks the credits of {@code drive}'s workspaces. */
    public CreditCheck(Drive drive) {
        super(drive);
    }

    @Override
    public String getName() {
        return NAME;
    }

    @Override
    public String getDescription() {
        return "Checks a workspace's monthly credit allowance before a run spends anything.";
    }

    @Override
    public TaskEffect effect() {
        return TaskEffect.NONE;
    }

    @Override
    public Set<String> okOutcomes() {
        return Set.of("ok", "low");
    }

    @Override
    public TaskResult run(TaskContext ctx) {
        Workspace w = workspace(ctx);
        Workspace.Credits credits = w.credits();
        BigDecimal spent = data(ctx).credits().spent(drive.month());
        BigDecimal left = credits.monthlyAllowance().subtract(spent);
        BigDecimal alertAt = credits.monthlyAllowance().multiply(BigDecimal.valueOf(credits.alertPercent())).divide(BigDecimal.valueOf(100), 4, RoundingMode.HALF_UP);
        TaskResult result;
        if (left.compareTo(credits.perRunReserve()) < 0) {
            result = TaskResult.outcome("exhausted").reason(
                    "this month has used " + money(spent) + " of its " + money(credits.monthlyAllowance())
                            + " allowance; a run needs " + money(credits.perRunReserve()) + " left. Raise the allowance or wait for next month.");
        } else if (spent.compareTo(alertAt) >= 0) {
            result = TaskResult.outcome("low").reason("this month has used " + money(spent) + " of its " + money(credits.monthlyAllowance()) + " allowance");
        } else {
            result = TaskResult.ok();
        }
        return result.with("spent", spent.doubleValue()).with("allowance", credits.monthlyAllowance().doubleValue()).with("left", left.doubleValue());
    }

    static String money(BigDecimal amount) {
        return amount.setScale(2, RoundingMode.HALF_UP).toPlainString();
    }
}
