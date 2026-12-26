package io.github.colamong.naite.spi;

import io.github.colamong.naite.Commit;
import java.time.Instant;

/**
 * The latest version of a bundle.
 *
 * @param undoCount history rows written since the last keyframe
 * @param undoBytes payload bytes of those rows; pruning does not lower either number
 */
public record Head(
        long version,
        Instant createdAt,
        byte[] stateHash,
        Commit commit,
        int nextDocId,
        int undoCount,
        long undoBytes) {

    /** A bundle that has no version yet. */
    public static final Head NEW = new Head(0, Instant.EPOCH, new byte[0], Commit.none(), 1, 0, 0);
}
