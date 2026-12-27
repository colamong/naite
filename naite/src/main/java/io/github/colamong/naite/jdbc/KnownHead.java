package io.github.colamong.naite.jdbc;

import io.github.colamong.naite.internal.RecentlyUsed;
import io.github.colamong.naite.spi.Head;
import io.github.colamong.naite.spi.HeadContent;
import io.github.colamong.naite.spi.HeadDoc;
import io.github.colamong.naite.spi.HeadUpdate;
import io.github.colamong.naite.spi.WriteSession;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The latest version of a bundle as it was read or saved. It never changes, so threads can share it. But it may be out of
 * date at any time, because other servers write too, so whoever uses it has to let the database check it.
 *
 * @param id the row of the bundle
 * @param contents the compressed content by document id, possibly of some documents only
 */
record KnownHead(long id, Head head, List<HeadDoc> docs, Map<Integer, byte[]> contents) implements WriteSession {

    /** Thrown if a save needs content that is not known. */
    static final class UnknownContentException extends RuntimeException {

        private static final long serialVersionUID = 1L;

        UnknownContentException() {
            super("the content of a document is not known", null, false, false);
        }
    }

    /** A rough guess of what the objects around a document take. */
    private static final int BYTES_PER_DOCUMENT = 250;

    private static final int BYTES_PER_BUNDLE = 500;

    /** What the latest version is once {@code update} is saved. */
    KnownHead after(HeadUpdate update) {
        Map<Integer, HeadContent> written = new HashMap<>();
        update.changed().forEach(content -> written.put(content.doc().id(), content));
        Set<Integer> removed = new HashSet<>(update.removals());

        List<HeadDoc> newDocs = new ArrayList<>(docs.size() + update.added().size());
        Map<Integer, byte[]> newContents = new HashMap<>();
        for (HeadDoc doc : docs) {
            if (removed.contains(doc.id())) {
                continue;
            }
            HeadContent change = written.get(doc.id());
            byte[] content = change == null ? contents.get(doc.id()) : change.content();
            newDocs.add(change == null ? doc : change.doc());
            if (content != null) {
                newContents.put(doc.id(), content);
            }
        }
        for (HeadContent content : update.added()) {
            newDocs.add(content.doc());
            newContents.put(content.doc().id(), content.content());
        }
        return new KnownHead(id, update.head(), newDocs, newContents);
    }

    static KnownHead of(long id, Head head, List<HeadContent> documents) {
        Map<Integer, byte[]> contents = new HashMap<>();
        documents.forEach(document -> contents.put(document.doc().id(), document.content()));
        return new KnownHead(id, head, documents.stream().map(HeadContent::doc).toList(), contents);
    }

    /** Whether the content of every document is known. */
    boolean isComplete() {
        return contents.size() == docs.size();
    }

    List<HeadContent> documents() {
        return docs.stream().map(doc -> new HeadContent(doc, contents.get(doc.id()))).toList();
    }

    boolean isSameVersionAs(long otherId, Head other) {
        return id == otherId
                && head.version() == other.version()
                && head.createdAt().equals(other.createdAt())
                && Arrays.equals(head.stateHash(), other.stateHash());
    }

    /** Adds the content that {@code other} knows of the same version. */
    KnownHead with(KnownHead other) {
        Map<Integer, byte[]> both = new HashMap<>(other.contents);
        both.putAll(contents);
        return new KnownHead(id, head, docs, both);
    }

    @Override
    public Map<Integer, byte[]> contents(Collection<Integer> docIds) {
        if (!contents.keySet().containsAll(docIds)) {
            throw new UnknownContentException();
        }
        return contents;
    }

    long bytes() {
        long bytes = BYTES_PER_BUNDLE + (long) BYTES_PER_DOCUMENT * docs.size();
        bytes += head.commit().author().map(RecentlyUsed::bytes).orElse(0L);
        bytes += head.commit().message().map(RecentlyUsed::bytes).orElse(0L);
        for (HeadDoc doc : docs) {
            bytes += RecentlyUsed.bytes(doc.key());
        }
        for (byte[] content : contents.values()) {
            bytes += content.length;
        }
        return bytes;
    }
}
