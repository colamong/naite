package io.github.colamong.naite;

import java.time.Duration;
import java.util.Optional;
import java.util.OptionalInt;

record RetentionLimits(OptionalInt maxVersions, Optional<Duration> maxAge, OptionalInt minVersions)
        implements Retention {

    RetentionLimits {
        if (maxVersions.isEmpty() && maxAge.isEmpty()) {
            throw new IllegalArgumentException("retention needs a maximum of versions, a maximum age, or both");
        }
        if (maxVersions.isPresent() && maxVersions.getAsInt() < 1) {
            throw new IllegalArgumentException("the maximum of versions must be at least 1");
        }
        if (maxAge.isPresent() && !maxAge.get().isPositive()) {
            throw new IllegalArgumentException("the maximum age must be positive");
        }
        if (minVersions.isPresent() && minVersions.getAsInt() < 1) {
            throw new IllegalArgumentException("the minimum of versions must be at least 1");
        }
        if (minVersions.orElse(1) > maxVersions.orElse(Integer.MAX_VALUE)) {
            throw new IllegalArgumentException("the minimum of " + minVersions.getAsInt()
                    + " versions must not be greater than the maximum of " + maxVersions.getAsInt());
        }
    }
}
