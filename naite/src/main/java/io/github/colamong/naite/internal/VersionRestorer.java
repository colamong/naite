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
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.TreeMap;

/** Walks back from the latest version or a keyframe to the requested version. */
public final class VersionRestorer {

    /** A document that is expanded only when its text is needed. */
    private sealed interface Doc {

        String key();

        int size();
    }

    private record Compressed(String key, int size, byte[] frame) implements Doc {}

    private record Expanded(String key, byte[] raw) implements Doc {

        @Override
        public int size() {
            return raw.length;
        }
    }

    /** Documents by id. */
    private final Map<Integer, Doc> docs = new TreeMap<>();

    private final DocCodec codec;

    private VersionRestorer(DocCodec codec) {
        this.codec = codec;
    }

    public static Snapshot restore(StoredVersion stored) {
        try (DocCodec codec = new DocCodec()) {
            return new VersionRestorer(codec).walk(stored);
        }
    }

    private Snapshot walk(StoredVersion stored) {
        for (HeadContent content : stored.headDocs()) {
            HeadDoc doc = content.doc();
            docs.put(doc.id(), new Compressed(doc.key(), doc.size(), content.content()));
        }
        for (HistoryRow row : stored.rows()) {
            stepBack(row);
        }
        if (stored.rows().isEmpty()) {
            Head head = stored.head();
            return snapshot(head.version(), head.createdAt(), head.commit(), head.stateHash());
        }
        HistoryRow row = stored.rows().getLast();
        return snapshot(row.version(), row.createdAt(), row.commit(), row.stateHash());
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
        Map<String, byte[]> hashes = new HashMap<>();
        Map<String, String> documents = new LinkedHashMap<>();
        // One buffer for all documents. Finishing them one by one keeps each in the processor's cache.
        byte[] buffer = new byte[largestCompressed()];
        for (Doc doc : docs.values()) {
            byte[] raw = switch (doc) {
                case Compressed compressed -> {
                    codec.expandFull(compressed.frame(), buffer, compressed.size());
                    yield buffer;
                }
                case Expanded expanded -> expanded.raw();
            };
            hashes.put(doc.key(), Hashes.document(raw, doc.size()));
            documents.put(doc.key(), Utf8.decode(raw, doc.size()));
        }
        if (!Arrays.equals(stateHash, Hashes.state(hashes))) {
            throw new CorruptedVersionException("version " + version + " does not match its hash");
        }
        return new Snapshot(version, createdAt, commit.author(), commit.message(), documents);
    }

    private int largestCompressed() {
        return docs.values().stream()
                .filter(Compressed.class::isInstance)
                .mapToInt(Doc::size)
                .max()
                .orElse(0);
    }
}
