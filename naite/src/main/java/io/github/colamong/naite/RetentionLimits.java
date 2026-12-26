package io.github.colamong.naite;

import java.time.Duration;
import java.util.Optional;
import java.util.OptionalInt;

record RetentionLimits(OptionalInt count, Optional<Duration> age) implements Retention {

    RetentionLimits {
        if (count.isEmpty() && age.isEmpty()) {
            throw new IllegalArgumentException("retention needs a count, an age, or both");
        }
        if (count.isPresent() && count.getAsInt() < 1) {
            throw new IllegalArgumentException("retention count must be at least 1");
        }
        if (age.isPresent() && !age.get().isPositive()) {
            throw new IllegalArgumentException("retention age must be positive");
        }
    }
}
