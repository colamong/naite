package io.github.colamong.naite.internal;

import io.github.colamong.naite.spi.ContentHint;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;

/**
 * What a caller wants to save. Hashes are computed here, before the bundle is locked.
 *
 * @param puts UTF-8 text by key
 * @param hashes the hash of each text in {@code puts}
 * @param removals keys that must exist and will be removed
 * @param whole whether documents that {@code puts} does not name are removed too
 */
public record Edit(Map<String, byte[]> puts, Map<String, byte[]> hashes, Set<String> removals, boolean whole) {

    /** Replaces the whole bundle. */
    public static Edit replace(Map<String, byte[]> state) {
        return new Edit(state, hash(state), Set.of(), true);
    }

    /** Changes the named documents and keeps the others. */
    public static Edit change(Map<String, byte[]> puts, Set<String> removals) {
        return new Edit(puts, hash(puts), removals, false);
    }

    /** @param stored whether the write needs what is stored, even if the storage remembers it */
    public ContentHint hint(boolean stored) {
        Map<String, byte[]> all = new HashMap<>(hashes);
        removals.forEach(key -> all.put(key, null));
        return new ContentHint(all, whole, stored);
    }

    private static Map<String, byte[]> hash(Map<String, byte[]> documents) {
        Map<String, byte[]> hashes = new HashMap<>();
        documents.forEach((key, raw) -> hashes.put(key, Hashes.document(raw)));
        return hashes;
    }
}
