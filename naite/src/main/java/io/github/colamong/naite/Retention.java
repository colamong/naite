package io.github.colamong.naite;

import java.time.Duration;
import java.util.Optional;
import java.util.OptionalInt;

/**
 * Which versions to keep. A version is removed when it breaks any of the given limits.
 * The latest version is always kept.
 */
public record Retention(OptionalInt count, Optional<Duration> age) {

    public Retention {
        if (count == null || age == null || (count.isEmpty() && age.isEmpty())) {
            throw new IllegalArgumentException("retention needs a count, an age, or both");
        }
        if (count.isPresent() && count.getAsInt() < 1) {
            throw new IllegalArgumentException("retention count must be at least 1");
        }
        if (age.isPresent() && !age.get().isPositive()) {
            throw new IllegalArgumentException("retention age must be positive");
        }
    }

    /** Keeps the newest {@code count} versions, counting the latest one. */
    public static Retention keepLast(int count) {
        return new Retention(OptionalInt.of(count), Optional.empty());
    }

    /** Keeps versions saved within {@code age}. */
    public static Retention maxAge(Duration age) {
        return new Retention(OptionalInt.empty(), Optional.ofNullable(age));
    }

    /**
     * Returns a copy that also removes all but the newest {@code count} versions. {@link #keepLast} is static and
     * would start over without the age.
     */
    public Retention andKeepLast(int count) {
        return new Retention(OptionalInt.of(count), age);
    }

    /**
     * Returns a copy that also removes versions older than {@code age}, even if the count would keep them.
     * {@link #maxAge} is static and would start over without the count.
     */
    public Retention andMaxAge(Duration age) {
        return new Retention(count, Optional.ofNullable(age));
    }
}
