package io.github.colamong.naite;

import io.github.colamong.naite.internal.Keys;
import io.github.colamong.naite.internal.UnifiedDiff;
import java.util.Collections;
import java.util.Objects;
import java.util.SortedMap;
import java.util.TreeMap;

/**
 * The differences between two sets of documents.
 *
 * @param changes the documents that differ, by key; it cannot be modified
 */
public record BundleDiff(SortedMap<String, DocumentChange> changes) {

    public BundleDiff {
        changes.forEach((key, change) -> {
            Objects.requireNonNull(key);
            Objects.requireNonNull(change);
        });
        changes = Collections.unmodifiableSortedMap(new TreeMap<>(changes));
    }

    /**
     * Returns a patch in the format of {@code git diff}. {@code git apply} reads it if every key is also a path that
     * Git accepts; it refuses paths such as {@code ../notes.md}. Each call compares every modified document line by line;
     * see {@link DocumentChange.Modified#lines()}.
     */
    public String toUnifiedDiff() {
        return UnifiedDiff.of(changes);
    }

    /** Names the documents that differ without their text. */
    @Override
    public String toString() {
        return "BundleDiff[changes=" + Keys.summary(changes.keySet()) + "]";
    }
}
