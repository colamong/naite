package io.github.colamong.naite.internal;

import io.github.colamong.naite.Commit;
import io.github.colamong.naite.CorruptedVersionException;
import io.github.colamong.naite.spi.Cutoff;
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
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

/** Adds one version: the new documents go to the head, and the way back goes to the history. */
public final class VersionWriter {

    private static final int MAX_DELTAS_PER_KEYFRAME = 128;

    /** How often a read may expand as much text as the whole bundle holds before it gets a keyframe. */
    private static final int MAX_EXPANSIONS_PER_KEYFRAME = 36;

    private final WriteSession session;
    private final DocCodec codec;
    private final Head head;
    private final Map<String, HeadDoc> docs = new LinkedHashMap<>();

    private VersionWriter(WriteSession session, DocCodec codec) {
        this.session = session;
        this.codec = codec;
        this.head = session.head();
        for (HeadDoc doc : session.docs()) {
            if (docs.put(doc.key(), doc) != null) {
                throw new CorruptedVersionException("the latest version has two documents with the same key");
            }
        }
    }

    /** Saves {@code edit} as a new version, removes the versions beyond {@code cutoff}, and returns the version. */
    public static long save(
            WriteSession session,
            Edit edit,
            SizeLimits limits,
            Commit commit,
            Optional<Cutoff> cutoff,
            Instant now) {
        try (DocCodec codec = new DocCodec()) {
            return new VersionWriter(session, codec).save(edit, limits, commit, cutoff, now);
        }
    }

    /** A set, because the save asks for each document whether it is in there. */
    private Set<String> removals(Edit edit) {
        if (edit.whole()) {
            return docs.keySet().stream()
                    .filter(key -> !edit.puts().containsKey(key))
                    .collect(Collectors.toCollection(LinkedHashSet::new));
        }
        for (String key : edit.removals()) {
            if (!docs.containsKey(key)) {
                throw new IllegalArgumentException("cannot remove a document that does not exist: " + key);
            }
        }
        return edit.removals();
    }

    private long save(
            Edit edit, SizeLimits limits, Commit commit, Optional<Cutoff> cutoff, Instant now) {
        Set<String> removals = removals(edit);
        Map<String, byte[]> hashes = new HashMap<>();
        docs.forEach((key, doc) -> hashes.put(key, doc.hash()));
        if (head.version() > 0) {
            requireSoundHead(hashes);
        }
        hashes.keySet().removeAll(removals);

        Map<String, byte[]> written = new LinkedHashMap<>();
        edit.puts().forEach((key, raw) -> {
            byte[] hash = edit.hashes().get(key);
            if (!Arrays.equals(hash, hashes.put(key, hash))) {
                written.put(key, raw);
            }
        });
        requireFits(limits, written, removals);

        int nextDocId = head.nextDocId();
        List<HeadContent> added = new ArrayList<>();
        List<HeadContent> changed = new ArrayList<>();
        for (Map.Entry<String, byte[]> entry : written.entrySet()) {
            String key = entry.getKey();
            byte[] raw = entry.getValue();
            HeadDoc old = docs.get(key);
            int id = old == null ? nextDocId : old.id();
            byte[] content = codec.full(raw);
            HeadDoc doc = new HeadDoc(id, key, hashes.get(key), raw.length, content.length);
            (old == null ? added : changed).add(new HeadContent(doc, content));
            if (old == null) {
                nextDocId = Math.incrementExact(nextDocId);
            }
        }

        boolean first = head.version() == 0;
        boolean keyframe = !first && needsKeyframe(written, removals);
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
                notBefore(head, now),
                Hashes.state(hashes),
                commit,
                nextDocId,
                delta ? head.undoCount() + 1 : 0,
                delta ? head.undoBytes() + superseded.orElseThrow().payload().length : 0);
        List<Integer> removedIds = removals.stream().map(key -> docs.get(key).id()).toList();
        session.apply(new HeadUpdate(next, added, changed, removedIds, superseded), cutoff);
        return next.version();
    }

    /** A new version built on damaged keys or hashes would get a hash of its own and look right. */
    private void requireSoundHead(Map<String, byte[]> hashes) {
        long bytes = 0;
        for (HeadDoc doc : docs.values()) {
            if (doc.id() >= head.nextDocId() || doc.size() < 0) {
                throw new CorruptedVersionException("the latest version has an impossible document number or size");
            }
            bytes += doc.size();
        }
        if (bytes > Limits.MAX_BUNDLE_BYTES || !Arrays.equals(head.stateHash(), Hashes.state(hashes))) {
            throw new CorruptedVersionException("the latest version does not match its hash");
        }
    }

    private void requireFits(SizeLimits limits, Map<String, byte[]> written, Set<String> removals) {
        long before = docs.values().stream().mapToLong(HeadDoc::size).sum();
        long bytes = before;
        for (String key : removals) {
            bytes -= docs.get(key).size();
        }
        for (Map.Entry<String, byte[]> entry : written.entrySet()) {
            HeadDoc old = docs.get(entry.getKey());
            bytes += entry.getValue().length - (old == null ? 0 : old.size());
        }
        limits.check(written, before, bytes);
    }

    /** Bounds the rows, the bytes and the expanded text that reading an old version takes. */
    private boolean needsKeyframe(Map<String, byte[]> written, Set<String> removals) {
        long storedBytes = docs.values().stream().mapToLong(HeadDoc::storedSize).sum();
        long textBytes = docs.values().stream().mapToLong(HeadDoc::size).sum();
        // Assumes that the versions since the last keyframe changed as much as this one.
        long expandedBytes = head.undoCount()
                * docs.values().stream()
                        .filter(doc -> written.containsKey(doc.key()) || removals.contains(doc.key()))
                        .mapToLong(HeadDoc::size)
                        .sum();
        return head.undoCount() >= MAX_DELTAS_PER_KEYFRAME
                || head.undoBytes() > storedBytes
                || textBytes > 0 && expandedBytes >= MAX_EXPANSIONS_PER_KEYFRAME * textBytes;
    }

    /** The time of the next version. Times never go back, and the database keeps microseconds. */
    static Instant notBefore(Head head, Instant now) {
        Instant time = now.truncatedTo(ChronoUnit.MICROS);
        return head.version() > 0 && time.isBefore(head.createdAt()) ? head.createdAt() : time;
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
            Map<String, byte[]> written, Set<String> removals, List<HeadContent> added) {
        List<HeadDoc> lost = new ArrayList<>();
        written.keySet().stream().filter(docs::containsKey).map(docs::get).forEach(lost::add);
        removals.stream().map(docs::get).forEach(lost::add);
        Map<Integer, byte[]> contents = session.contents(lost.stream().map(HeadDoc::id).toList());

        List<UndoPayload.Entry> entries = new ArrayList<>();
        for (HeadDoc doc : lost) {
            byte[] content = contents.get(doc.id());
            byte[] raw = expandVerified(doc, content);
            byte[] newer = written.get(doc.key());
            byte[] delta = newer == null ? null : codec.delta(newer, raw);
            if (delta == null || delta.length >= content.length) {
                entries.add(whole(doc, content));
            } else {
                // From here on the old text exists only as this delta.
                if (!Arrays.equals(raw, codec.expandDelta(newer, delta, raw.length))) {
                    throw new CorruptedVersionException("a new delta does not rebuild the document it replaces");
                }
                entries.add(new UndoPayload.Entry.Delta(doc.id(), raw.length, delta));
            }
        }
        added.forEach(content -> entries.add(new UndoPayload.Entry.Absent(content.doc().id())));
        return entries;
    }

    private static UndoPayload.Entry whole(HeadDoc doc, byte[] content) {
        return new UndoPayload.Entry.Full(doc.id(), doc.key(), doc.size(), content);
    }

    private byte[] expandVerified(HeadDoc doc, byte[] content) {
        if (content == null) {
            throw new CorruptedVersionException("the content of a stored document is missing");
        }
        byte[] raw = codec.expandFull(content, doc.size());
        if (!Arrays.equals(doc.hash(), Hashes.document(raw))) {
            throw new CorruptedVersionException("a stored document does not match its hash");
        }
        return raw;
    }
}
