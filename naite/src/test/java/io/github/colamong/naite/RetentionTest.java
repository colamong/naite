package io.github.colamong.naite;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import java.time.Duration;
import org.junit.jupiter.api.Test;

class RetentionTest {

    @Test
    void combinesCountAndAge() {
        Retention retention = Retention.keepLast(3).andMaxAge(Duration.ofDays(1));

        assertThat(retention.count()).hasValue(3);
        assertThat(retention.age()).contains(Duration.ofDays(1));
        assertThat(retention).isEqualTo(Retention.maxAge(Duration.ofDays(1)).andKeepLast(3));
    }

    @Test
    void rejectsLimitsThatWouldKeepNothing() {
        assertThatIllegalArgumentException().isThrownBy(() -> Retention.keepLast(0));
        assertThatIllegalArgumentException().isThrownBy(() -> Retention.maxAge(Duration.ZERO));
        assertThatIllegalArgumentException().isThrownBy(() -> Retention.maxAge(Duration.ofSeconds(-1)));
        assertThatIllegalArgumentException().isThrownBy(() -> Retention.maxAge(null));
    }
}
