package io.github.colamong.naite.internal;

import io.github.colamong.naite.Retention;
import java.time.DateTimeException;
import java.time.Instant;

/** Turns a retention age into a point in time. */
public final class Expiry {

    /** Older than any version. PostgreSQL stores nothing before 4713 BC. */
    private static final Instant BEFORE_ALL_VERSIONS = Instant.parse("-4711-01-01T00:00:00Z");

    private Expiry() {}

    /** Versions saved before this moment are too old. */
    public static Instant oldestKept(Retention retention, Instant now) {
        if (retention.age().isEmpty()) {
            return BEFORE_ALL_VERSIONS;
        }
        try {
            Instant oldest = now.minus(retention.age().get());
            return oldest.isBefore(BEFORE_ALL_VERSIONS) ? BEFORE_ALL_VERSIONS : oldest;
        } catch (DateTimeException | ArithmeticException e) {
            return BEFORE_ALL_VERSIONS; // The age reaches back before Instant.MIN.
        }
    }
}
