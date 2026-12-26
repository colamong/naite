package io.github.colamong.naite.internal;

import io.github.colamong.naite.Commit;
import io.github.colamong.naite.CorruptedVersionException;
import io.github.colamong.naite.spi.Head;
import io.github.colamong.naite.spi.HeadContent;
import io.github.colamong.naite.spi.HeadDoc;
import io.github.colamong.naite.spi.HeadUpdate;
import io.github.colamong.naite.spi.HistoryRow;
import io.github.colamong.naite.spi.WriteSession;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/** Adds one version: the new documents go to the head, and the way back goes to the history. */
public final class VersionWriter {

    static final int MAX_DELTAS_PER_KEYFRAME = 128;

    private final WriteSession session;
    private final Head head;
    private final Map<String, HeadDoc> docs = new LinkedHashMap<>();

    private VersionWriter(WriteSession session) {
        this.session = session;
        this.head = session.head();
        session.docs().forEach(doc -> docs.put(doc.key(), doc));
    }

    /** Saves {@code state} as the whole bundle and returns the new version. */
    public static long replace(WriteSession session, Map<String, byte[]> state, Commit commit, Instant now) {
        VersionWriter writer = new VersionWriter(session);
        List<String> removals =
                writer.docs.keySet().stream().filter(key -> !state.containsKey(key)).toList();
        return writer.save(state, removals, commit, now);
    }

    /** Saves the latest state with some documents written and others removed, and returns the new version. */
    public static long change(
            WriteSession session, Map<String, byte[]> puts, Set<String> removals, Commit commit, Instant now) {
        VersionWriter writer = new VersionWriter(session);
        for (String key : removals) {
            if (!writer.docs.containsKey(key)) {
                throw new IllegalArgumentException("cannot remove a document that does not exist: " + key);
            }
        }
        return writer.save(puts, removals, commit, now);
    }

    private long save(Map<String, byte[]> puts, Collection<String> removals, Commit commit, Instant now) {
        Map<String, byte[]> hashes = new HashMap<>();
        docs.forEach((key, doc) -> hashes.put(key, doc.hash()));
        hashes.keySet().removeAll(removals);

        Map<String, byte[]> written = new LinkedHashMap<>();
        puts.forEach((key, raw) -> {
            byte[] hash = Hashes.document(raw);
            if (!Arrays.equals(hash, hashes.put(key, hash))) {
                written.put(key, raw);
            }
        });
        requireBundleFits(written, removals);

        int nextDocId = head.nextDocId();
        List<HeadContent> upserts = new ArrayList<>();
        List<Integer> added = new ArrayList<>();
        for (Map.Entry<String, byte[]> entry : written.entrySet()) {
            String key = entry.getKey();
            byte[] raw = entry.getValue();
            HeadDoc old = docs.get(key);
            int id = old == null ? nextDocId : old.id();
            if (old == null) {
                nextDocId = Math.incrementExact(nextDocId);
                added.add(id);
            }
            byte[] content = DocCodec.full(raw);
            upserts.add(new HeadContent(new HeadDoc(id, key, hashes.get(key), raw.length, content.length), content));
        }

        boolean first = head.version() == 0;
        boolean keyframe = !first && needsKeyframe();
        Optional<HistoryRow> superseded = first
                ? Optional.empty()
                : Optional.of(new HistoryRow(
                        head.version(),
                        head.createdAt(),
                        head.stateHash(),
                        head.commit(),
                        keyframe,
                        UndoPayload.encode(keyframe ? everything() : wayBack(written, removals, added))));
        boolean delta = !first && !keyframe;
        Head next = new Head(
                head.version() + 1,
                notBeforeHead(now.truncatedTo(ChronoUnit.MICROS)),
                Hashes.state(hashes),
                commit,
                nextDocId,
                delta ? head.undoCount() + 1 : 0,
                delta ? head.undoBytes() + superseded.orElseThrow().payload().length : 0);
        session.apply(new HeadUpdate(
                next, upserts, removals.stream().map(key -> docs.get(key).id()).toList(), superseded));
        return next.version();
    }

    private void requireBundleFits(Map<String, byte[]> written, Collection<String> removals) {
        long bytes = docs.values().stream().mapToLong(HeadDoc::size).sum();
        for (String key : removals) {
            bytes -= docs.get(key).size();
        }
        for (Map.Entry<String, byte[]> entry : written.entrySet()) {
            HeadDoc old = docs.get(entry.getKey());
            bytes += entry.getValue().length - (old == null ? 0 : old.size());
        }
        if (bytes > Limits.MAX_BUNDLE_BYTES) {
            throw new IllegalArgumentException(
                    "the documents of a bundle are longer than " + Limits.MAX_BUNDLE_BYTES + " UTF-8 bytes");
        }
    }

    /** Bounds both the rows and the bytes that reading an old version takes. */
    private boolean needsKeyframe() {
        long latestBytes = docs.values().stream().mapToLong(HeadDoc::storedSize).sum();
        return head.undoCount() >= MAX_DELTAS_PER_KEYFRAME || head.undoBytes() > latestBytes;
    }

    private Instant notBeforeHead(Instant now) {
        return head.version() > 0 && now.isBefore(head.createdAt()) ? head.createdAt() : now;
    }

    private List<UndoPayload.Entry> everything() {
        Map<Integer, byte[]> contents =
                session.contents(docs.values().stream().map(HeadDoc::id).toList());
        List<UndoPayload.Entry> entries = new ArrayList<>();
        for (HeadDoc doc : docs.values()) {
            byte[] content = contents.get(doc.id());
            expandVerified(doc, content); // Damaged content must not spread into the history.
            entries.add(whole(doc, content));
        }
        return entries;
    }

    private List<UndoPayload.Entry> wayBack(
            Map<String, byte[]> written, Collection<String> removals, List<Integer> added) {
        List<HeadDoc> lost = new ArrayList<>();
        written.keySet().stream().filter(docs::containsKey).map(docs::get).forEach(lost::add);
        removals.stream().map(docs::get).forEach(lost::add);
        Map<Integer, byte[]> contents = session.contents(lost.stream().map(HeadDoc::id).toList());

        List<UndoPayload.Entry> entries = new ArrayList<>();
        for (HeadDoc doc : lost) {
            byte[] content = contents.get(doc.id());
            byte[] raw = expandVerified(doc, content);
            byte[] newer = written.get(doc.key());
            byte[] delta = newer == null ? null : DocCodec.delta(newer, raw);
            if (delta == null || delta.length >= content.length) {
                entries.add(whole(doc, content));
            } else {
                // From here on the old text exists only as this delta.
                if (!Arrays.equals(raw, DocCodec.expandDelta(newer, delta, raw.length))) {
                    throw new CorruptedVersionException("a new delta does not rebuild the document it replaces");
                }
                entries.add(new UndoPayload.Entry.Delta(doc.id(), raw.length, delta));
            }
        }
        added.forEach(id -> entries.add(new UndoPayload.Entry.Absent(id)));
        return entries;
    }

    private static UndoPayload.Entry whole(HeadDoc doc, byte[] content) {
        return new UndoPayload.Entry.Full(doc.id(), doc.key(), doc.size(), content);
    }

    private static byte[] expandVerified(HeadDoc doc, byte[] content) {
        if (content == null) {
            throw new CorruptedVersionException("the content of a stored document is missing");
        }
        byte[] raw = DocCodec.expandFull(content, doc.size());
        if (!Arrays.equals(doc.hash(), Hashes.document(raw))) {
            throw new CorruptedVersionException("a stored document does not match its hash");
        }
        return raw;
    }
}
