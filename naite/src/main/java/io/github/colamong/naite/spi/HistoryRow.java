package io.github.colamong.naite.spi;

import io.github.colamong.naite.Commit;
import java.time.Instant;

/**
 * An older version. It is written once and never changed.
 *
 * @param keyframe whether the payload holds the whole version instead of the way back from the next one
 */
public record HistoryRow(
        long version, Instant createdAt, byte[] stateHash, Commit commit, boolean keyframe, byte[] payload) {}
