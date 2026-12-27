package io.github.colamong.naite.spi;

import java.time.Instant;

/**
 * Which versions to remove: those that are not among the newest {@code maxVersions}, and those that were replaced before
 * {@code since}. The latest version always stays.
 *
 * <p>A version is replaced when the next one is saved, which is {@code createdAt} of the next one. Versions and times grow
 * together, so the versions to remove are always the oldest ones.
 *
 * @param maxVersions how many of the newest versions may stay, counting the latest; {@link Long#MAX_VALUE} for no limit
 * @param since in microseconds, like the times of the versions; {@link Instant#MIN} for no limit
 */
public record Cutoff(long maxVersions, Instant since) {}
