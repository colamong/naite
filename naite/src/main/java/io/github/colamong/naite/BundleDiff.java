package io.github.colamong.naite;

import io.github.colamong.naite.internal.UnifiedDiff;
import java.util.SortedMap;

/**
 * The differences between two versions.
 *
 * @param changes the documents that differ, by key; it cannot be modified
 */
public record BundleDiff(long before, long after, SortedMap<String, DocumentChange> changes) {

    /**
     * Returns a patch in the format of {@code git diff}. {@code git apply} reads it if every key is also a path that
     * Git accepts; it refuses paths such as {@code ../notes.md}.
     */
    public String toUnifiedDiff() {
        return UnifiedDiff.of(changes);
    }
}
