package io.github.colamong.naite.internal;

import io.github.colamong.naite.Commit;
import io.github.colamong.naite.CorruptedVersionException;
import io.github.colamong.naite.Snapshot;
import io.github.colamong.naite.spi.Head;
import io.github.colamong.naite.spi.HeadContent;
import io.github.colamong.naite.spi.HeadDoc;
import io.github.colamong.naite.spi.HistoryRow;
import io.github.colamong.naite.spi.StoredVersion;
import java.time.Instant;
import java.util.Arrays;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.LongPredicate;

/** Walks back from the latest version or a keyframe to the requested version. */
public final class VersionRestorer {

    /** A document that is expanded only when its text is needed. */
    private sealed interface Doc {

        String key();

        int size();
    }

    private record Compressed(String key, int size, byte[] frame) implements Doc {

        Compressed {
            DocCodec.requireDeclaredSize(frame, size);
        }
    }

    private record Expanded(String key, byte[] raw) implements Doc {

        @Override
        public int size() {
            return raw.length;
        }
    }

    private record Finished(byte[] hash, String text) {}

    /** Documents by id. */
    private final Map<Integer, Doc> docs = new TreeMap<>();

    /** Two versions share the documents that did not change between them. */
    private final Map<Doc, Finished> finished = new IdentityHashMap<>();

    private final DocCodec codec;

    private VersionRestorer(DocCodec codec) {
        this.codec = codec;
    }

    /** Rebuilds the requested version. */
    public static Snapshot restore(StoredVersion stored) {
        long requested = requested(stored);
        return restore(stored, requested).get(requested);
    }

    /** Rebuilds the requested version, and also {@code other} if the rows pass it on the way. */
    public static Map<Long, Snapshot> restore(StoredVersion stored, long other) {
        try (DocCodec codec = new DocCodec()) {
            return new VersionRestorer(codec).walk(stored, version -> version == other || version == requested(stored));
        }
    }

    private static long requested(StoredVersion stored) {
        return stored.rows().isEmpty()
                ? stored.head().version()
                : stored.rows().getLast().version();
    }

    private Map<Long, Snapshot> walk(StoredVersion stored, LongPredicate wanted) {
        Map<Long, Snapshot> found = new HashMap<>();
        for (HeadContent content : stored.headDocs()) {
            HeadDoc doc = content.doc();
            docs.put(doc.id(), new Compressed(doc.key(), doc.size(), content.content()));
        }
        Head head = stored.head();
        boolean startsAtHead = stored.rows().isEmpty() || !stored.rows().getFirst().keyframe();
        if (startsAtHead && wanted.test(head.version())) {
            found.put(head.version(), snapshot(head.version(), head.createdAt(), head.commit(), head.stateHash()));
        }
        long newer = startsAtHead ? head.version() : stored.rows().getFirst().version() + 1;
        for (HistoryRow row : stored.rows()) {
            if (row.version() != newer - 1) {
                throw new CorruptedVersionException("version " + (newer - 1) + " is missing from the history");
            }
            newer = row.version();
            stepBack(row);
            if (wanted.test(row.version())) {
                found.put(row.version(), snapshot(row.version(), row.createdAt(), row.commit(), row.stateHash()));
            }
        }
        return found;
    }

    private void stepBack(HistoryRow row) {
        if (row.keyframe()) {
            docs.clear();
        }
        for (UndoPayload.Entry entry : UndoPayload.decode(row.payload())) {
            switch (entry) {
                case UndoPayload.Entry.Delta(int id, int size, byte[] frame) -> {
                    Doc newer = existing(id);
                    byte[] base = switch (newer) {
                        case Compressed doc -> codec.expandFull(doc.frame(), doc.size());
                        case Expanded doc -> doc.raw();
                    };
                    docs.put(id, new Expanded(newer.key(), codec.expandDelta(base, frame, size)));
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

    private Snapshot snapshot(long version, Instant createdAt, Commit commit, byte[] stateHash) {
        requireBundleSize(version);
        Map<String, byte[]> hashes = new HashMap<>();
        Map<String, String> documents = new LinkedHashMap<>();
        // One buffer for all documents. Finishing them one by one keeps each in the processor's cache.
        byte[] buffer = new byte[largestCompressed()];
        for (Doc doc : docs.values()) {
            Finished document = finished.computeIfAbsent(doc, unfinished -> finish(unfinished, buffer));
            if (hashes.put(doc.key(), document.hash()) != null) {
                throw new CorruptedVersionException("version " + version + " has two documents with the same key");
            }
            documents.put(doc.key(), document.text());
        }
        if (!Arrays.equals(stateHash, Hashes.state(hashes))) {
            throw new CorruptedVersionException("version " + version + " does not match its hash");
        }
        return new Snapshot(version, createdAt, commit.author(), commit.message(), documents);
    }

    /** Damaged rows can claim far more text than was ever saved. */
    private void requireBundleSize(long version) {
        if (docs.values().stream().mapToLong(Doc::size).sum() > Limits.MAX_BUNDLE_BYTES) {
            throw new CorruptedVersionException(
                    "version " + version + " is longer than " + Limits.MAX_BUNDLE_BYTES + " bytes");
        }
    }

    private Finished finish(Doc doc, byte[] buffer) {
        byte[] raw = switch (doc) {
            case Compressed compressed -> {
                codec.expandFull(compressed.frame(), buffer, compressed.size());
                yield buffer;
            }
            case Expanded expanded -> expanded.raw();
        };
        return new Finished(Hashes.document(raw, doc.size()), Utf8.decode(raw, doc.size()));
    }

    private int largestCompressed() {
        return docs.values().stream()
                .filter(Compressed.class::isInstance)
                .mapToInt(Doc::size)
                .max()
                .orElse(0);
    }
}
