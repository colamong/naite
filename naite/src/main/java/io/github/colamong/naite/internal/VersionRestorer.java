package io.github.colamong.naite.internal;

import io.github.colamong.naite.Commit;
import io.github.colamong.naite.CorruptedVersionException;
import io.github.colamong.naite.Snapshot;
import io.github.colamong.naite.spi.Head;
import io.github.colamong.naite.spi.HeadContent;
import io.github.colamong.naite.spi.HistoryRow;
import io.github.colamong.naite.spi.StoredVersion;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.TreeMap;

/** Walks back from the latest version or a keyframe to the requested version. */
public final class VersionRestorer {

    private record Doc(String key, byte[] raw) {}

    /** Documents by id. */
    private final Map<Integer, Doc> docs = new TreeMap<>();

    private VersionRestorer() {}

    public static Snapshot restore(StoredVersion stored) {
        VersionRestorer restorer = new VersionRestorer();
        for (HeadContent content : stored.headDocs()) {
            byte[] raw = DocCodec.expandFull(content.content(), content.doc().size());
            restorer.docs.put(content.doc().id(), new Doc(content.doc().key(), raw));
        }
        for (HistoryRow row : stored.rows()) {
            restorer.stepBack(row);
        }
        if (stored.rows().isEmpty()) {
            Head head = stored.head();
            return restorer.snapshot(head.version(), head.createdAt(), head.commit(), head.stateHash());
        }
        HistoryRow row = stored.rows().getLast();
        return restorer.snapshot(row.version(), row.createdAt(), row.commit(), row.stateHash());
    }

    private void stepBack(HistoryRow row) {
        if (row.keyframe()) {
            docs.clear();
        }
        for (UndoPayload.Entry entry : UndoPayload.decode(row.payload())) {
            switch (entry) {
                case UndoPayload.Entry.Delta(int id, int size, byte[] frame) -> {
                    Doc newer = existing(id);
                    docs.put(id, new Doc(newer.key(), DocCodec.expandDelta(newer.raw(), frame, size)));
                }
                case UndoPayload.Entry.Full(int id, String key, int size, byte[] frame) ->
                        docs.put(id, new Doc(key, DocCodec.expandFull(frame, size)));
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
        docs.values().forEach(doc -> hashes.put(doc.key(), Hashes.document(doc.raw())));
        if (!Arrays.equals(stateHash, Hashes.state(hashes))) {
            throw new CorruptedVersionException("version " + version + " does not match its hash");
        }
        Map<String, String> documents = new LinkedHashMap<>();
        docs.values().forEach(doc -> documents.put(doc.key(), new String(doc.raw(), StandardCharsets.UTF_8)));
        return new Snapshot(version, createdAt, commit.author(), commit.message(), documents);
    }
}
