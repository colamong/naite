package io.github.colamong.naite.internal;

import io.github.colamong.naite.Retention;
import io.github.colamong.naite.spi.Cutoff;
import java.time.DateTimeException;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;

/** Turns a retention into what it means at one moment, so that no storage has to interpret it. */
public final class Expiry {

    private Expiry() {}

    public static Cutoff cutoff(Retention retention, Instant now) {
        return new Cutoff(
                retention.maxVersions().isPresent() ? retention.maxVersions().getAsInt() : Long.MAX_VALUE,
                retention.maxAge().map(age -> before(now, age)).orElse(Instant.MIN),
                retention.minVersions().orElse(1));
    }

    /** In microseconds, like the times of the versions. Otherwise a version that was just replaced could be too old. */
    private static Instant before(Instant now, Duration age) {
        try {
            return now.truncatedTo(ChronoUnit.MICROS).minus(age.truncatedTo(ChronoUnit.MICROS));
        } catch (DateTimeException | ArithmeticException e) {
            return Instant.MIN; // The age reaches back before Instant.MIN.
        }
    }
}
