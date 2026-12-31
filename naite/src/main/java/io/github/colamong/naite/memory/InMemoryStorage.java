package io.github.colamong.naite.memory;

import io.github.colamong.naite.Commit;
import io.github.colamong.naite.VersionConflictException;
import io.github.colamong.naite.VersionInfo;
import io.github.colamong.naite.spi.BundleStorage;
import io.github.colamong.naite.spi.ContentHint;
import io.github.colamong.naite.spi.Cutoff;
import io.github.colamong.naite.spi.Head;
import io.github.colamong.naite.spi.HeadContent;
import io.github.colamong.naite.spi.HeadDoc;
import io.github.colamong.naite.spi.HeadUpdate;
import io.github.colamong.naite.spi.HistoryRow;
import io.github.colamong.naite.spi.StoredVersion;
import io.github.colamong.naite.spi.WriteSession;
import java.sql.Connection;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.NavigableMap;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import java.util.stream.Stream;

/** Keeps versions in this process. Meant for tests. */
public final class InMemoryStorage implements BundleStorage {

    /** Never modified after it is published, so readers need no lock. */
    private record Bundle(Head head, Map<Integer, HeadContent> docs, NavigableMap<Long, HistoryRow> history) {}

    private final Map<String, Bundle> bundles = new ConcurrentHashMap<>();

    @Override
    public synchronized void write(
            String bundle, long expectedVersion, ContentHint hint, Function<WriteSession, HeadUpdate> work) {
        Bundle current = bundles.getOrDefault(bundle, new Bundle(Head.NEW, Map.of(), new TreeMap<>()));
        if (current.head().version() != expectedVersion) {
            throw new VersionConflictException(bundle, expectedVersion, current.head().version());
        }
        Session session = new Session(current);
        session.apply(work.apply(session));
        bundles.put(bundle, session.bundle);
    }

    @Override
    public Optional<StoredVersion> load(String bundle, OptionalLong version) {
        Bundle current = bundles.get(bundle);
        if (current == null) {
            return Optional.empty();
        }
        List<HeadContent> headDocs = List.copyOf(current.docs().values());
        if (version.isEmpty() || version.getAsLong() == current.head().version()) {
            return Optional.of(new StoredVersion(current.head(), headDocs, List.of()));
        }
        if (!current.history().containsKey(version.getAsLong())) {
            return Optional.empty();
        }
        List<HistoryRow> rows = new ArrayList<>();
        for (HistoryRow row : current.history().tailMap(version.getAsLong(), true).values()) {
            rows.addFirst(row);
            if (row.keyframe()) {
                return Optional.of(new StoredVersion(current.head(), List.of(), rows));
            }
        }
        return Optional.of(new StoredVersion(current.head(), headDocs, rows));
    }

    @Override
    public List<HistoryRow> history(String bundle, long fromVersion, int limit) {
        Bundle current = bundles.get(bundle);
        if (current == null || !current.history().containsKey(fromVersion)) {
            return List.of();
        }
        return current.history().headMap(fromVersion, true).descendingMap().values().stream()
                .limit(limit)
                .toList();
    }

    @Override
    public List<VersionInfo> versions(String bundle, long fromVersion, int limit) {
        Bundle current = bundles.get(bundle);
        if (current == null) {
            return List.of();
        }
        Head head = current.head();
        return Stream.concat(
                        Stream.of(info(head.version(), head.createdAt(), head.commit())),
                        current.history().descendingMap().values().stream()
                                .map(row -> info(row.version(), row.createdAt(), row.commit())))
                .filter(info -> info.version() <= fromVersion)
                .limit(limit)
                .toList();
    }

    @Override
    public synchronized int prune(String bundle, Cutoff cutoff) {
        Bundle current = bundles.get(bundle);
        if (current == null) {
            return 0;
        }
        Session session = new Session(current);
        int removed = session.prune(cutoff);
        bundles.put(bundle, session.bundle);
        return removed;
    }

    @Override
    public List<String> bundles(String after, int limit) {
        return bundles.keySet().stream()
                .filter(name -> name.compareTo(after) > 0)
                .sorted()
                .limit(limit)
                .toList();
    }

    /** There is no transaction to join, so the connection is ignored. */
    @Override
    public BundleStorage on(Connection connection) {
        return this;
    }

    private static VersionInfo info(long version, Instant createdAt, Commit commit) {
        return new VersionInfo(version, createdAt, commit.author(), commit.message());
    }

    private static final class Session implements WriteSession {

        private Bundle bundle;

        private Session(Bundle bundle) {
            this.bundle = bundle;
        }

        @Override
        public Head head() {
            return bundle.head();
        }

        @Override
        public List<HeadDoc> docs() {
            return bundle.docs().values().stream().map(HeadContent::doc).toList();
        }

        @Override
        public Map<Integer, byte[]> contents(Collection<Integer> docIds) {
            Map<Integer, byte[]> contents = new HashMap<>();
            docIds.forEach(id -> contents.put(id, bundle.docs().get(id).content()));
            return contents;
        }

        private void apply(HeadUpdate update) {
            Map<Integer, HeadContent> docs = new TreeMap<>(bundle.docs());
            update.removals().forEach(docs::remove);
            Stream.concat(update.added().stream(), update.changed().stream())
                    .forEach(content -> docs.put(content.doc().id(), content));
            NavigableMap<Long, HistoryRow> history = new TreeMap<>(bundle.history());
            update.superseded().ifPresent(row -> history.put(row.version(), row));
            bundle = new Bundle(update.head(), docs, history);
            update.cutoff().ifPresent(this::prune);
        }

        private int prune(Cutoff cutoff) {
            Head head = head();
            long firstByCount = head.version() - cutoff.maxVersions() + 1;
            // The version before the first one that was saved in time was the latest until then.
            long firstReplacedInTime = bundle.history().values().stream()
                    .filter(row -> !row.createdAt().isBefore(cutoff.since()))
                    .mapToLong(row -> row.version() - 1)
                    .findFirst()
                    .orElse(head.createdAt().isBefore(cutoff.since()) ? head.version() : head.version() - 1);
            long firstByAge = Math.min(head.version() - cutoff.minVersions() + 1, firstReplacedInTime);
            NavigableMap<Long, HistoryRow> kept =
                    new TreeMap<>(bundle.history().tailMap(Math.max(firstByCount, firstByAge), true));
            int removed = bundle.history().size() - kept.size();
            bundle = new Bundle(head, bundle.docs(), kept);
            return removed;
        }
    }
}
