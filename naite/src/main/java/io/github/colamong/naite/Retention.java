package io.github.colamong.naite;

import java.time.Duration;
import java.util.Optional;
import java.util.OptionalInt;

/**
 * Which versions to remove: those beyond a maximum number, and those beyond a maximum age. A minimum number of versions
 * stays however old they are. The latest version always stays.
 *
 * <p>An interface, because Java then refuses {@code maxVersions(100).maxAge(age)}, which would drop the count.
 */
public sealed interface Retention permits RetentionLimits {

    /** Removes all but the newest {@code count} versions, counting the latest one. */
    static Retention maxVersions(int count) {
        return new RetentionLimits(OptionalInt.of(count), Optional.empty(), OptionalInt.empty());
    }

    /**
     * Keeps every version that was the latest at some time within {@code age}. A version gets old from the moment the next
     * one replaced it, so a save never removes the version that it replaces.
     */
    static Retention maxAge(Duration age) {
        return new RetentionLimits(OptionalInt.empty(), Optional.ofNullable(age), OptionalInt.empty());
    }

    /** How many of the newest versions may stay, if that is limited. */
    OptionalInt maxVersions();

    /** How long versions may stay after they were replaced, if that is limited. */
    Optional<Duration> maxAge();

    /** How many of the newest versions stay however old they are, if that was given. */
    OptionalInt minVersions();

    /** Returns a copy that also removes all but the newest {@code count} versions. */
    default Retention andMaxVersions(int count) {
        return new RetentionLimits(OptionalInt.of(count), maxAge(), minVersions());
    }

    /** Returns a copy that also removes versions replaced longer than {@code age} ago, however few there are. */
    default Retention andMaxAge(Duration age) {
        return new RetentionLimits(maxVersions(), maxAge(age).maxAge(), minVersions());
    }

    /**
     * Returns a copy that keeps the newest {@code count} versions, counting the latest one, even if they are too old. Leave
     * it out if everything has to be gone after the maximum age.
     */
    default Retention andMinVersions(int count) {
        return new RetentionLimits(maxVersions(), maxAge(), OptionalInt.of(count));
    }
}
