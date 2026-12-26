package io.github.colamong.naite.internal;

import io.github.colamong.naite.Commit;
import io.github.colamong.naite.Retention;
import io.github.colamong.naite.spi.Head;
import io.github.colamong.naite.spi.HeadContent;
import io.github.colamong.naite.spi.HeadDoc;
import io.github.colamong.naite.spi.HeadUpdate;
import io.github.colamong.naite.spi.HistoryRow;
import io.github.colamong.naite.spi.WriteSession;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Adds a version without trusting the latest one.
 *
 * <p>The latest documents move to the history as they are, in a keyframe that keeps the hash of the version. So each
 * older version can be read exactly if it could be read before, and damage is still found.
 */
public final class HeadRepair {

    private HeadRepair() {}

    /** Saves {@code edit}, which must name the whole bundle, as a new version and returns the version. */
    public static long save(
            WriteSession session, Edit edit, Commit commit, Optional<Retention> retention, Instant now) {
        Limits.bundleSize(edit.puts().values().stream().mapToLong(raw -> raw.length).sum());
        Head head = session.head();
        List<HeadDoc> old = session.docs();
        List<Integer> oldIds = old.stream().map(HeadDoc::id).toList();

        // The rows of the old documents are deleted in the same statement, so their numbers are taken. Others can start
        // again from 1, whatever the damaged bundle says: the keyframe keeps them apart from the older history.
        Set<Integer> used = new HashSet<>(oldIds);
        int nextDocId = 1;
        List<HeadContent> added = new ArrayList<>();
        try (DocCodec codec = new DocCodec()) {
            for (Map.Entry<String, byte[]> entry : edit.puts().entrySet()) {
                while (used.contains(nextDocId)) {
                    nextDocId++;
                }
                String key = entry.getKey();
                byte[] raw = entry.getValue();
                byte[] content = codec.full(raw);
                HeadDoc doc = new HeadDoc(nextDocId, key, edit.hashes().get(key), raw.length, content.length);
                added.add(new HeadContent(doc, content));
                nextDocId++;
            }
        }

        HistoryRow superseded = new HistoryRow(
                head.version(),
                head.createdAt(),
                head.stateHash(),
                head.commit(),
                true,
                UndoPayload.encode(asStored(old, session.contents(oldIds))));
        Head next = new Head(
                head.version() + 1,
                VersionWriter.notBefore(head, now),
                Hashes.state(edit.hashes()),
                commit,
                nextDocId,
                0,
                0);
        session.apply(new HeadUpdate(next, added, oldIds, Optional.of(superseded)), retention, now);
        return next.version();
    }

    /** The payload has no negative numbers. A damaged one becomes another one that is as wrong. */
    private static List<UndoPayload.Entry> asStored(List<HeadDoc> docs, Map<Integer, byte[]> contents) {
        Set<Integer> used = new HashSet<>(contents.keySet());
        int unused = Integer.MAX_VALUE; // From the end, far from the numbers in the older history.
        List<UndoPayload.Entry> entries = new ArrayList<>();
        for (HeadDoc doc : docs) {
            int id = doc.id();
            if (id < 0) {
                while (!used.add(unused)) {
                    unused--;
                }
                id = unused;
            }
            int size = doc.size() < 0 ? Integer.MAX_VALUE : doc.size();
            entries.add(new UndoPayload.Entry.Full(id, doc.key(), size, contents.get(doc.id())));
        }
        return entries;
    }
}
