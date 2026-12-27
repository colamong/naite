package io.github.colamong.naite.spi;

import java.util.Map;

/**
 * Which latest documents a write is about to replace, so that a storage can read their content together with the
 * lock. A storage may ignore it: {@link WriteSession#contents} must return any document that is asked for.
 *
 * @param hashes the new content hash by key, or a null hash for a document that will be removed
 * @param whole whether documents that {@code hashes} does not name will be removed too
 * @param stored whether the write needs what is stored, even if the storage remembers the latest version
 */
public record ContentHint(Map<String, byte[]> hashes, boolean whole, boolean stored) {

    public ContentHint(Map<String, byte[]> hashes, boolean whole) {
        this(hashes, whole, false);
    }
}
