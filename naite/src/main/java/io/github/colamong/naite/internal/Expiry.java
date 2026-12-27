package io.github.colamong.naite.internal;

import io.github.colamong.naite.Retention;
import io.github.colamong.naite.spi.Head;
import java.time.DateTimeException;
import java.time.Instant;
import java.time.temporal.ChronoUnit;

/**
 * Turns a retention age into a point in time.
 *
 * <p>A version gets old from the moment the next one replaced it, which is when the next one was saved. So the versions to
 * keep start with the one before the first that was saved since {@link #start}.
 */
public final class Expiry {

    /** Older than any version. PostgreSQL stores nothing before 4713 BC. */
    private static final Instant BEFORE_ALL_VERSIONS = Instant.parse("-4711-01-01T00:00:00Z");

    private Expiry() {}

    /** Versions replaced before this moment are too old. It is in microseconds, like the times of the versions. */
    public static Instant start(Retention retention, Instant now) {
        if (retention.age().isEmpty()) {
            return BEFORE_ALL_VERSIONS;
        }
        try {
            Instant oldest = now.truncatedTo(ChronoUnit.MICROS)
                    .minus(retention.age().get().truncatedTo(ChronoUnit.MICROS));
            return oldest.isBefore(BEFORE_ALL_VERSIONS) ? BEFORE_ALL_VERSIONS : oldest;
        } catch (DateTimeException | ArithmeticException e) {
            return BEFORE_ALL_VERSIONS; // The age reaches back before Instant.MIN.
        }
    }

    /** The first version saved since {@code start} if no older version was, or the next one to come. */
    public static long firstSavedSince(Instant start, Head latest) {
        return latest.createdAt().isBefore(start) ? latest.version() + 1 : latest.version();
    }
}
