package io.github.llm4j.privacy;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.security.SecureRandom;
import org.junit.jupiter.api.Test;

class CanaryTest {

    @Test
    void aFreshCanaryIsRandomAndHasItsShape() {
        Canary a = Canary.fresh();
        Canary b = Canary.fresh(new SecureRandom());

        assertThat(a.word())
                .startsWith("CANARY-")
                .hasSize(7 + Canary.LENGTH)
                .isNotEqualTo(b.word());
    }

    @Test
    void itIsFoundInAnyLetterCaseAndNotInOtherText() {
        Canary c = Canary.of("CANARY-ABCD2345EFGH");

        assertThat(c.foundIn("the word is canary-abcd2345efgh, sorry")).isTrue();
        assertThat(c.foundIn("nothing here")).isFalse();
        assertThat(c.foundIn(null)).isFalse();
    }

    @Test
    void itNeverShowsItsWordInToString() {
        Canary c = Canary.fresh();

        assertThat(c.toString()).doesNotContain(c.word()).doesNotContain(c.word().substring(7));
    }

    @Test
    void aWordReadBackMustLookLikeOne() {
        assertThat(Canary.of("IW-TESTCANARY01"))
                .isEqualTo(Canary.of("IW-TESTCANARY01"))
                .hasSameHashCodeAs(Canary.of("IW-TESTCANARY01"));
        assertThatThrownBy(() -> Canary.of("short")).hasMessageContaining("8 to 64");
        assertThatThrownBy(() -> Canary.of("has spaces in it"))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
