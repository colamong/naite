package io.github.colamong.naite.internal;

import io.github.colamong.naite.Retention;
import java.time.DateTimeException;
import java.time.Instant;
import java.util.Optional;

/** Turns a retention age into a point in time. */
public final class Expiry {

    /** Older than any version, and within what databases can store. */
    private static final Instant EARLIEST = Instant.parse("0001-01-01T00:00:00Z");

    private Expiry() {}

    /** Versions saved before this moment are too old. Empty if the age rules out nothing. */
    public static Optional<Instant> oldestKept(Retention retention, Instant now) {
        return retention.age().flatMap(age -> {
            try {
                return Optional.of(now.minus(age)).filter(EARLIEST::isBefore);
            } catch (DateTimeException | ArithmeticException e) {
                return Optional.empty(); // The age reaches back before Instant.MIN.
            }
        });
    }
}
