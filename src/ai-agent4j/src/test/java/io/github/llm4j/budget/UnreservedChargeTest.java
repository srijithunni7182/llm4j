package io.github.llm4j.budget;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import org.junit.jupiter.api.Test;

/** Spend that was never reserved (a batch read after a restart) is recorded, never refused. */
class UnreservedChargeTest {

    @Test
    void anUnreservedChargeIsAddedToEveryMember() {
        Budget run = Budget.builder().name("run").tokens(1_000).build();
        Budget day = Budget.builder().name("day").calls(10).build();
        BudgetSet set = BudgetSet.of(run, day);

        set.charge(new Charge(100, 50, 2, BigDecimal.ONE, false));

        assertThat(run.spent().promptTokens()).isEqualTo(100);
        assertThat(run.spent().completionTokens()).isEqualTo(50);
        assertThat(day.spent().calls()).isEqualTo(2);
    }

    @Test
    void itIsNeverRefusedButTheNextReservationIs() {
        Budget run = Budget.builder().name("run").calls(1).build();
        BudgetSet set = BudgetSet.of(run);

        set.charge(new Charge(10, 10, 3, BigDecimal.ZERO, false));

        assertThat(run.spent().calls()).isEqualTo(3);
        assertThatThrownBy(() -> set.reserve(1, 10L, null)).isInstanceOf(BudgetExceeded.class);
    }

    @Test
    void anEmptySetAcceptsAChargeAndNeedsOne() {
        BudgetSet.of().charge(new Charge(1, 1, 1, BigDecimal.ZERO, false));
        assertThatThrownBy(() -> BudgetSet.of().charge(null))
                .isInstanceOf(NullPointerException.class);
    }
}
