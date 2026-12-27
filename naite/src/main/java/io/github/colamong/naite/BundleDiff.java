package io.github.colamong.naite;

import io.github.colamong.naite.internal.Differ;
import io.github.colamong.naite.internal.Limits;
import io.github.colamong.naite.internal.UnifiedDiff;
import java.util.HashMap;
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
     * It reads and saves nothing. The size and the characters of a text are checked by saving, not here.
     *
     * @throws IllegalArgumentException if a map or a text is null, or if a key is one that saving refuses
     */
    public static BundleDiff between(Map<String, String> before, Map<String, String> after) {
        return new BundleDiff(Differ.diff(checkedCopy(before), checkedCopy(after)));
    }

    /** The copy tells keys apart as saving does, whatever the map of the caller takes for equal. */
    private static Map<String, String> checkedCopy(Map<String, String> documents) {
        if (documents == null) {
            throw new IllegalArgumentException("documents must not be null");
        }
        Map<String, String> copy = new HashMap<>();
        documents.forEach((key, text) -> {
            Limits.documentKey(key);
            if (text == null) {
                throw new IllegalArgumentException("document text must not be null");
            }
            copy.put(key, text);
        });
        return copy;
    }

    /**
     * Returns a patch in the format of {@code git diff}. {@code git apply} reads it if every key is also a path that
     * Git accepts; it refuses paths such as {@code ../notes.md}. Each call compares every modified document line by line;
     * see {@link DocumentChange.Modified#lines()}.
     */
    public String toUnifiedDiff() {
        return UnifiedDiff.of(changes);
    }
}
