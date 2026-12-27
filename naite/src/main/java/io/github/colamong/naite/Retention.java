package io.github.colamong.naite;

import java.time.Duration;
import java.util.Optional;
import java.util.OptionalInt;

/**
 * Which versions to keep. A version is removed when it breaks any of the given limits.
 * The latest version is always kept.
 *
 * <p>An interface, because Java then refuses {@code maxVersions(100).maxAge(age)}, which would drop the count.
 */
public sealed interface Retention permits RetentionLimits {

    /** Removes all but the newest {@code count} versions, counting the latest one. */
    static Retention maxVersions(int count) {
        return new RetentionLimits(OptionalInt.of(count), Optional.empty());
    }

    /**
     * Keeps every version that was the latest at some time within {@code age}. A version gets old from the moment the next
     * one replaced it, so a save never removes the version that it replaces.
     */
    static Retention maxAge(Duration age) {
        return new RetentionLimits(OptionalInt.empty(), Optional.ofNullable(age));
    }

    /** How many of the newest versions may stay, if that is limited. */
    OptionalInt maxVersions();

    /** How long versions may stay after they were replaced, if that is limited. */
    Optional<Duration> maxAge();

    /** Returns a copy that also removes all but the newest {@code count} versions. */
    default Retention andMaxVersions(int count) {
        return new RetentionLimits(OptionalInt.of(count), maxAge());
    }

    /** Returns a copy that also removes versions replaced longer than {@code age} ago, even if the count would keep them. */
    default Retention andMaxAge(Duration age) {
        return new RetentionLimits(maxVersions(), maxAge(age).maxAge());
    }
}
