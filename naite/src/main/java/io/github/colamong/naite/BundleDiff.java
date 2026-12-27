package io.github.colamong.naite;

import io.github.colamong.naite.internal.Differ;
import io.github.colamong.naite.internal.UnifiedDiff;
import java.util.Map;
import java.util.SortedMap;

/**
 * The differences between two sets of documents.
 *
 * @param changes the documents that differ, by key; it cannot be modified
 */
public record BundleDiff(SortedMap<String, DocumentChange> changes) {

    /**
     * Compares any two sets of documents, for example those of a {@link Snapshot} with a draft that is not saved.
     * It reads and saves nothing. Limits such as the size of a document are checked by saving, not here.
     *
     * @throws IllegalArgumentException if a map, a key or a text is null
     */
    public static BundleDiff between(Map<String, String> before, Map<String, String> after) {
        requireNoNulls(before);
        requireNoNulls(after);
        return new BundleDiff(Differ.diff(before, after));
    }

    private static void requireNoNulls(Map<String, String> documents) {
        if (documents == null) {
            throw new IllegalArgumentException("documents must not be null");
        }
        documents.forEach((key, text) -> {
            if (key == null) {
                throw new IllegalArgumentException("document key must not be null");
            }
            if (text == null) {
                throw new IllegalArgumentException("document text must not be null");
            }
        });
    }

    /**
     * Returns a patch in the format of {@code git diff}. {@code git apply} reads it if every key is also a path that
     * Git accepts; it refuses paths such as {@code ../notes.md}.
     */
    public String toUnifiedDiff() {
        return UnifiedDiff.of(changes);
    }
}
