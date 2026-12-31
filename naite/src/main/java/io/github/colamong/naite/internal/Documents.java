package io.github.colamong.naite.internal;

import io.github.colamong.naite.CorruptedVersionException;
import io.github.colamong.naite.spi.HeadContent;
import io.github.colamong.naite.spi.HeadDoc;
import io.github.colamong.naite.spi.HistoryRow;
import io.github.colamong.naite.spi.StoredVersion;
import java.util.Collection;
import java.util.Map;
import java.util.TreeMap;

/** The documents of one version, which can be taken back to the version before. Nothing here checks a hash. */
final class Documents {

    /** A document that is expanded only when its text is needed. Two versions share those that did not change. */
    sealed interface Doc {

        String key();

        int size();
    }

    record Compressed(String key, int size, byte[] frame) implements Doc {

        Compressed {
            DocCodec.requireDeclaredSize(frame, size);
        }
    }

    record Expanded(String key, byte[] raw) implements Doc {

        @Override
        public int size() {
            return raw.length;
        }
    }

    private final Map<Integer, Doc> docs = new TreeMap<>();
    private final DocCodec codec;
    private long version;

    /** Starts where the rows of {@code stored} start: at the latest version, or right after a keyframe. */
    Documents(StoredVersion stored, DocCodec codec) {
        this.codec = codec;
        for (HeadContent content : stored.headDocs()) {
            HeadDoc doc = content.doc();
            docs.put(doc.id(), new Compressed(doc.key(), doc.size(), content.content()));
        }
        this.version =
                startsAtHead(stored) ? stored.head().version() : stored.rows().getFirst().version() + 1;
    }

    static boolean startsAtHead(StoredVersion stored) {
        return stored.rows().isEmpty() || !stored.rows().getFirst().keyframe();
    }

    /** By number. */
    Map<Integer, Doc> byId() {
        return docs;
    }

    Collection<Doc> all() {
        return docs.values();
    }

    byte[] text(Doc doc) {
        return switch (doc) {
            case Compressed compressed -> codec.expandFull(compressed.frame(), compressed.size());
            case Expanded expanded -> expanded.raw();
        };
    }

    /** Goes to the version of {@code row}, which must be the one before. */
    void stepBack(HistoryRow row) {
        if (row.version() != version - 1) {
            throw new CorruptedVersionException("version " + (version - 1) + " is missing from the history");
        }
        version = row.version();
        if (row.keyframe()) {
            docs.clear();
        }
        for (UndoPayload.Entry entry : UndoPayload.decode(row.payload())) {
            switch (entry) {
                case UndoPayload.Entry.Delta(int id, int size, byte[] frame) -> {
                    Doc newer = existing(id);
                    docs.put(id, new Expanded(newer.key(), codec.expandDelta(text(newer), frame, size)));
                }
                case UndoPayload.Entry.Full(int id, String key, int size, byte[] frame) ->
                        docs.put(id, new Compressed(key, size, frame));
                case UndoPayload.Entry.Absent(int id) -> {
                    existing(id);
                    docs.remove(id);
                }
            }
        }
    }

    private Doc existing(int id) {
        Doc doc = docs.get(id);
        if (doc == null) {
            throw new CorruptedVersionException("a history row refers to a document that does not exist");
        }
        return doc;
    }

    /** Damaged rows can claim far more text than was ever saved. */
    void requireBundleSize() {
        if (docs.values().stream().mapToLong(Doc::size).sum() > Limits.MAX_BUNDLE_BYTES) {
            throw new CorruptedVersionException(
                    "version " + version + " is longer than " + Limits.MAX_BUNDLE_BYTES + " bytes");
        }
    }
}
