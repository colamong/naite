package io.github.colamong.naite.internal;

import io.github.colamong.naite.Commit;
import io.github.colamong.naite.CorruptedVersionException;
import io.github.colamong.naite.Snapshot;
import io.github.colamong.naite.internal.Documents.Compressed;
import io.github.colamong.naite.internal.Documents.Doc;
import io.github.colamong.naite.internal.Documents.Expanded;
import io.github.colamong.naite.spi.Head;
import io.github.colamong.naite.spi.HistoryRow;
import io.github.colamong.naite.spi.StoredVersion;
import java.time.Instant;
import java.util.Arrays;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.LongPredicate;

/** Walks back from the latest version or a keyframe to the requested version. */
public final class VersionRestorer {

    private record Finished(byte[] hash, String text) {}

    /** Two versions share the documents that did not change between them. */
    private final Map<Doc, Finished> finished = new IdentityHashMap<>();

    private final DocCodec codec;
    private final Documents docs;

    private VersionRestorer(StoredVersion stored, DocCodec codec) {
        this.codec = codec;
        this.docs = new Documents(stored, codec);
    }

    /** Rebuilds the requested version. */
    public static Snapshot restore(StoredVersion stored) {
        long requested = requested(stored);
        return restore(stored, requested).get(requested);
    }

    /** Rebuilds the requested version, and also {@code other} if the rows pass it on the way. */
    public static Map<Long, Snapshot> restore(StoredVersion stored, long other) {
        try (DocCodec codec = new DocCodec()) {
            return new VersionRestorer(stored, codec)
                    .walk(stored, version -> version == other || version == requested(stored));
        }
    }

    private static long requested(StoredVersion stored) {
        return stored.rows().isEmpty()
                ? stored.head().version()
                : stored.rows().getLast().version();
    }

    private Map<Long, Snapshot> walk(StoredVersion stored, LongPredicate wanted) {
        Map<Long, Snapshot> found = new HashMap<>();
        Head head = stored.head();
        if (Documents.startsAtHead(stored) && wanted.test(head.version())) {
            found.put(head.version(), snapshot(head.version(), head.createdAt(), head.commit(), head.stateHash()));
        }
        for (HistoryRow row : stored.rows()) {
            docs.stepBack(row);
            if (wanted.test(row.version())) {
                found.put(row.version(), snapshot(row.version(), row.createdAt(), row.commit(), row.stateHash()));
            }
        }
        return found;
    }

    private Snapshot snapshot(long version, Instant createdAt, Commit commit, byte[] stateHash) {
        docs.requireBundleSize();
        Map<String, byte[]> hashes = new HashMap<>();
        Map<String, String> documents = new LinkedHashMap<>();
        // One buffer for all documents. Finishing them one by one keeps each in the processor's cache.
        byte[] buffer = new byte[largestCompressed()];
        for (Doc doc : docs.all()) {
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
        return docs.all().stream()
                .filter(Compressed.class::isInstance)
                .mapToInt(Doc::size)
                .max()
                .orElse(0);
    }
}
