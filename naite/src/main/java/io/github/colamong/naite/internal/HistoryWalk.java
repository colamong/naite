package io.github.colamong.naite.internal;

import io.github.colamong.naite.Commit;
import io.github.colamong.naite.CorruptedVersionException;
import io.github.colamong.naite.VersionInfo;
import io.github.colamong.naite.internal.Documents.Doc;
import io.github.colamong.naite.spi.BundleStorage;
import io.github.colamong.naite.spi.Head;
import io.github.colamong.naite.spi.HistoryRow;
import io.github.colamong.naite.spi.StoredVersion;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;
import java.util.Queue;

/**
 * Goes from one version to the ones before it, and only expands the documents that change on the way. Every version it
 * stops at has matched its hash.
 *
 * <p>Older versions are read in parts, so they may be pruned meanwhile. Then the history ends where the walk is.
 */
public final class HistoryWalk implements AutoCloseable {

    private static final int ROWS_AT_ONCE = 100;

    /** The hash of a document that has been expanded once. */
    private record Hashed(Doc doc, byte[] hash) {}

    private final BundleStorage storage;
    private final String bundle;
    private final DocCodec codec = new DocCodec();
    private final Documents docs;
    private final Queue<HistoryRow> rows = new ArrayDeque<>();

    /** By document number. */
    private final Map<Integer, Hashed> hashed = new HashMap<>();

    private Map<String, Hashed> byKey;
    private VersionInfo version;

    /** Starts at the version that {@code start} rebuilds. As in a read, those on the way there need not be sound. */
    public HistoryWalk(BundleStorage storage, String bundle, StoredVersion start) {
        this.storage = storage;
        this.bundle = bundle;
        try {
            this.docs = new Documents(start, codec);
            start.rows().forEach(docs::stepBack);
            if (start.rows().isEmpty()) {
                Head head = start.head();
                stopAt(head.version(), head.createdAt(), head.commit(), head.stateHash());
            } else {
                stopAt(start.rows().getLast());
            }
        } catch (RuntimeException | Error e) {
            codec.close();
            throw e;
        }
    }

    VersionInfo version() {
        return version;
    }

    /** Returns null if the version has no such document. */
    byte[] hash(String key) {
        Hashed document = byKey.get(key);
        return document == null ? null : document.hash();
    }

    byte[] text(String key) {
        return docs.text(byKey.get(key).doc());
    }

    /** Goes to the version before, or returns false if it does not exist or was removed by retention. */
    boolean stepBack() {
        long before = version.version() - 1;
        if (rows.isEmpty() && before > 0) {
            rows.addAll(storage.history(bundle, before, ROWS_AT_ONCE));
        }
        HistoryRow row = rows.poll();
        if (row == null) {
            return false;
        }
        docs.stepBack(row);
        stopAt(row);
        return true;
    }

    private void stopAt(HistoryRow row) {
        stopAt(row.version(), row.createdAt(), row.commit(), row.stateHash());
    }

    private void stopAt(long number, Instant createdAt, Commit commit, byte[] stateHash) {
        docs.requireBundleSize();
        hashed.keySet().retainAll(docs.byId().keySet());
        byKey = new HashMap<>();
        Map<String, byte[]> hashes = new HashMap<>();
        docs.byId().forEach((id, doc) -> {
            Hashed document = hashed.get(id);
            if (document == null || document.doc() != doc) {
                document = new Hashed(doc, Hashes.document(docs.text(doc)));
                hashed.put(id, document);
            }
            byKey.put(doc.key(), document);
            if (hashes.put(doc.key(), document.hash()) != null) {
                throw new CorruptedVersionException("version " + number + " has two documents with the same key");
            }
        });
        if (!Arrays.equals(stateHash, Hashes.state(hashes))) {
            throw new CorruptedVersionException("version " + number + " does not match its hash");
        }
        version = new VersionInfo(number, createdAt, commit.author(), commit.message());
    }

    @Override
    public void close() {
        codec.close();
    }
}
