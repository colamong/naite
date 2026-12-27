package io.github.colamong.naite.internal;

import io.github.colamong.naite.Snapshot;
import io.github.colamong.naite.spi.Head;
import io.github.colamong.naite.spi.HeadContent;
import io.github.colamong.naite.spi.StoredVersion;
import java.util.Arrays;
import java.util.Map;

/**
 * Documents that were decoded and found to match the hash. Whatever version has that hash has these documents, so they
 * can never be out of date.
 *
 * @param bytes about how much memory they take
 */
public record KnownText(byte[] stateHash, Map<String, String> documents, long bytes) {

    /** A rough guess of what the objects around a document take. */
    private static final int BYTES_PER_DOCUMENT = 200;

    private static final int BYTES_PER_BUNDLE = 400;

    /** @param snapshot what {@code latest} was restored to */
    public static KnownText of(StoredVersion latest, Snapshot snapshot) {
        long bytes = BYTES_PER_BUNDLE;
        for (HeadContent content : latest.headDocs()) {
            String key = content.doc().key();
            int length = snapshot.documents().get(key).length();
            boolean ascii = length == content.doc().size(); // In UTF-8, and then a string takes a byte per character.
            bytes += BYTES_PER_DOCUMENT + RecentlyUsed.bytes(key) + (ascii ? length : 2L * length);
        }
        return new KnownText(latest.head().stateHash().clone(), snapshot.documents(), bytes);
    }

    public boolean belongsTo(Head head) {
        return Arrays.equals(stateHash, head.stateHash());
    }

    public Snapshot at(Head head) {
        return new Snapshot(
                head.version(), head.createdAt(), head.commit().author(), head.commit().message(), documents);
    }
}
