package io.github.colamong.naite;

import io.github.colamong.naite.internal.Differ;
import io.github.colamong.naite.internal.DocumentHistory;
import io.github.colamong.naite.internal.Edit;
import io.github.colamong.naite.internal.Expiry;
import io.github.colamong.naite.internal.HeadRepair;
import io.github.colamong.naite.internal.HistoryWalk;
import io.github.colamong.naite.internal.KnownText;
import io.github.colamong.naite.internal.Limits;
import io.github.colamong.naite.internal.RecentlyUsed;
import io.github.colamong.naite.internal.SizeLimits;
import io.github.colamong.naite.internal.VersionRestorer;
import io.github.colamong.naite.internal.VersionWriter;
import io.github.colamong.naite.jdbc.PostgresSchema;
import io.github.colamong.naite.jdbc.PostgresStorage;
import io.github.colamong.naite.memory.InMemoryStorage;
import io.github.colamong.naite.spi.BundleStorage;
import io.github.colamong.naite.spi.Cutoff;
import io.github.colamong.naite.spi.StoredVersion;
import java.sql.Connection;
import java.time.Clock;
import java.time.Instant;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.function.BiConsumer;
import java.util.function.Function;
import java.util.function.Supplier;
import javax.sql.DataSource;

/**
 * Keeps every version of a bundle of text documents.
 *
 * <p>A bundle is a name and a set of documents that are saved, read and restored together. Each save makes
 * one new version, numbered from 1. Instances are safe for use by several threads.
 */
public final class Naite {

    private final BundleStorage storage;
    private final Clock clock;
    private final Optional<Retention> retention;
    private final SizeLimits limits;
    private final RecentlyUsed<KnownText> latestTexts;

    private Naite(
            BundleStorage storage,
            Clock clock,
            Optional<Retention> retention,
            SizeLimits limits,
            RecentlyUsed<KnownText> latestTexts) {
        this.storage = storage;
        this.clock = clock;
        this.retention = retention;
        this.limits = limits;
        this.latestTexts = latestTexts;
    }

    /**
     * Keeps versions in PostgreSQL 16 or later. Each call uses one connection and its own transaction.
     *
     * @see #createSchema(DataSource)
     */
    public static Builder jdbc(DataSource dataSource) {
        return using(new PostgresStorage(dataSource)).headCacheBytes(Builder.DEFAULT_HEAD_CACHE_BYTES);
    }

    /** Creates the tables in the current schema if they do not exist. Existing tables are left as they are. */
    public static void createSchema(DataSource dataSource) {
        PostgresSchema.create(dataSource);
    }

    /** Keeps versions in this process. Meant for tests; see {@link #on(Connection)} for what it cannot do. */
    public static Builder inMemory() {
        return using(new InMemoryStorage());
    }

    /** Keeps versions in a storage of your own. */
    public static Builder using(BundleStorage storage) {
        return new Builder(storage);
    }

    /** Same as {@link #save(String, long, Map, Commit)} without an author or a message. */
    public long save(String bundle, long expectedVersion, Map<String, String> state) {
        return save(bundle, expectedVersion, state, Commit.none());
    }

    /**
     * Saves {@code state} as the whole content of the bundle. Documents it does not name are removed.
     *
     * @param expectedVersion the version this state is based on, or 0 to create the bundle
     * @return the new version
     * @throws VersionConflictException if the bundle is at another version; nothing is saved
     * @throws IllegalArgumentException if a new or changed document or the bundle is longer than this instance allows
     * @throws CorruptedVersionException if this has to read damaged parts of the latest version; see {@link #repair}
     */
    public long save(String bundle, long expectedVersion, Map<String, String> state, Commit commit) {
        return write(bundle, expectedVersion, Edit.replace(encode(state)), limits, commit);
    }

    /** Same as {@link #save(String, long, Changes, Commit)} without an author or a message. */
    public long save(String bundle, long expectedVersion, Changes changes) {
        return save(bundle, expectedVersion, changes, Commit.none());
    }

    /**
     * Saves a new version that differs from the latest one only by {@code changes}.
     *
     * @param expectedVersion the version these changes are based on, or 0 to create the bundle
     * @return the new version
     * @throws VersionConflictException if the bundle is at another version; nothing is saved
     * @throws IllegalArgumentException if a changed document or the bundle is longer than this instance allows
     */
    public long save(String bundle, long expectedVersion, Changes changes, Commit commit) {
        if (changes == null) {
            throw new IllegalArgumentException("changes must not be null");
        }
        Edit edit = Edit.change(encode(changes.puts()), changes.removals());
        return write(bundle, expectedVersion, edit, limits, commit);
    }

    /**
     * Saves {@code state} as the whole content of the bundle without reading the text of the latest version. Meant for
     * a bundle whose latest version is damaged, where {@link #save} throws {@link CorruptedVersionException}. Take the
     * state from a version that can still be read, or from a copy of your own.
     *
     * <p>The damaged version moves to the history as it is, and retention applies as after any save. Reading it, or an
     * older version that depends on it, still throws {@link CorruptedVersionException}. It is not checked whether the
     * latest version really is damaged. Each call stores a full copy of that version, so do not use it for ordinary saves.
     * The limits of the {@link Builder} do not apply, so that a state that was saved under higher ones can be put back.
     *
     * @param expectedVersion the latest version of the bundle, which {@link #versions(String)} still lists
     * @return the new version
     * @throws VersionConflictException if the bundle is at another version; nothing is saved
     */
    public long repair(String bundle, long expectedVersion, Map<String, String> state, Commit commit) {
        Limits.bundleName(bundle);
        Limits.commit(commit);
        if (expectedVersion < 1) {
            throw new IllegalArgumentException("a bundle without versions cannot be repaired");
        }
        Edit edit = Edit.replace(encode(state));
        storage.write(bundle, expectedVersion, edit.hint(true), session -> {
            Instant now = clock.instant();
            return HeadRepair.save(session, edit, commit, cutoff(now), now);
        });
        return expectedVersion + 1;
    }

    /** Reads the latest version, or nothing if the bundle does not exist. */
    public Optional<Snapshot> latest(String bundle) {
        Limits.bundleName(bundle);
        return named(bundle, () -> storage.load(bundle, OptionalLong.empty()).map(stored -> decode(bundle, stored)));
    }

    private Snapshot decode(String bundle, StoredVersion latest) {
        KnownText known = latestTexts.get(bundle);
        if (known != null && known.belongsTo(latest.head())) {
            return known.at(latest.head());
        }
        Snapshot snapshot = VersionRestorer.restore(latest);
        latestTexts.put(bundle, KnownText.of(latest, snapshot));
        return snapshot;
    }

    /**
     * Reads one version.
     *
     * @throws VersionNotFoundException if it does not exist or was removed by retention
     */
    public Snapshot read(String bundle, long version) {
        return named(bundle, () -> VersionRestorer.restore(load(bundle, version)));
    }

    /** Lists all versions, newest first. */
    public List<VersionInfo> versions(String bundle) {
        return versions(bundle, Long.MAX_VALUE, Integer.MAX_VALUE);
    }

    /** Lists at most {@code limit} versions, newest first, starting at {@code fromVersion}. */
    public List<VersionInfo> versions(String bundle, long fromVersion, int limit) {
        Limits.bundleName(bundle);
        if (limit < 1) {
            throw new IllegalArgumentException("limit must be at least 1");
        }
        return storage.versions(bundle, fromVersion, limit);
    }

    /**
     * Lists the versions that added, changed or removed one document, newest first. It is empty if no version did.
     *
     * <p>The oldest version that retention has kept is left out, because nobody knows any more what it changed.
     */
    public List<VersionInfo> versions(String bundle, String key) {
        return versions(bundle, key, Long.MAX_VALUE, Integer.MAX_VALUE);
    }

    /**
     * Lists at most {@code limit} versions that added, changed or removed one document, newest first, starting at
     * {@code fromVersion}. For the next page, pass the number before the last version of this one.
     */
    public List<VersionInfo> versions(String bundle, String key, long fromVersion, int limit) {
        Limits.bundleName(bundle);
        Limits.documentKey(key);
        if (limit < 1) {
            throw new IllegalArgumentException("limit must be at least 1");
        }
        return named(bundle, () -> newestUpTo(bundle, fromVersion)
                .map(start -> walk(bundle, start, walk -> DocumentHistory.changes(walk, key, limit)))
                .orElse(List.of()));
    }

    private Optional<StoredVersion> newestUpTo(String bundle, long version) {
        Optional<StoredVersion> latest = storage.load(bundle, OptionalLong.empty());
        if (latest.isEmpty() || latest.get().head().version() <= version) {
            return latest;
        }
        Optional<StoredVersion> stored = storage.load(bundle, OptionalLong.of(version));
        // Pruning takes the oldest versions first, so all before this one are gone too, unless it was lost.
        if (stored.isEmpty() && !storage.versions(bundle, version, 1).isEmpty()) {
            throw new CorruptedVersionException("version " + version + " is missing from the history");
        }
        return stored;
    }

    private <R> R walk(String bundle, StoredVersion start, Function<HistoryWalk, R> work) {
        try (HistoryWalk walk = new HistoryWalk(storage, bundle, start)) {
            return work.apply(walk);
        }
    }

    /**
     * Tells for each line of a document which version wrote it.
     *
     * <p>Lines are compared as {@link DocumentChange.Modified#lines()} does, version by version. So a line that a restore
     * brought back was written by the restore, and so were all lines of a document that was removed and added again.
     *
     * @throws VersionNotFoundException if the version does not exist or was removed by retention
     * @throws DocumentNotFoundException if the version has no such document
     */
    public List<BlamedLine> blame(String bundle, String key, long version) {
        Limits.documentKey(key);
        return named(bundle, () -> walk(bundle, load(bundle, version), walk -> DocumentHistory.blame(walk, key)))
                .orElseThrow(() -> new DocumentNotFoundException(bundle, version, key));
    }

    /** Lists the names of all bundles, sorted. */
    public List<String> bundles() {
        return bundles("", Integer.MAX_VALUE);
    }

    /**
     * Lists at most {@code limit} names of bundles, sorted, starting with the first one after {@code after}.
     *
     * @param after the last name of the previous page, or an empty string for the first page
     */
    public List<String> bundles(String after, int limit) {
        if (after == null || !after.isEmpty()) {
            Limits.bundleName(after);
        }
        if (limit < 1) {
            throw new IllegalArgumentException("limit must be at least 1");
        }
        return storage.bundles(after, limit);
    }

    /**
     * Compares documents that need not be saved, for example those of a {@link Snapshot} with a draft. It neither reads
     * nor saves anything.
     *
     * <p>The limits of the {@link Builder} apply to what {@code after} changes, as if {@code before} was saved already. If
     * {@code before} is a draft too, call {@code diff(Map.of(), before)} first to check it as well.
     *
     * @throws IllegalArgumentException if saving {@code after} as the next version of {@code before} would be refused
     */
    public BundleDiff diff(Map<String, String> before, Map<String, String> after) {
        Map<String, String> oldTexts = new HashMap<>();
        Map<String, String> newTexts = new HashMap<>();
        Map<String, byte[]> old = encode(before, oldTexts::put);
        Map<String, byte[]> written = encode(after, newTexts::put);
        long oldBytes = bytes(old);
        long newBytes = bytes(written);
        written.entrySet().removeIf(document -> Arrays.equals(document.getValue(), old.get(document.getKey())));
        limits.check(written, oldBytes, newBytes);
        return new BundleDiff(Differ.diff(oldTexts, newTexts));
    }

    private static long bytes(Map<String, byte[]> documents) {
        return documents.values().stream().mapToLong(text -> text.length).sum();
    }

    /**
     * Compares two versions.
     *
     * @throws VersionNotFoundException if one of them does not exist or was removed by retention
     */
    public BundleDiff diff(String bundle, long before, long after) {
        long older = Math.min(before, after);
        long newer = Math.max(before, after);
        Map<Long, Snapshot> snapshots = new HashMap<>(
                named(bundle, () -> VersionRestorer.restore(load(bundle, older), newer)));
        // Reading the older version starts at the nearest keyframe, which may lie before the newer one.
        snapshots.computeIfAbsent(newer, version -> read(bundle, version));
        return new BundleDiff(Differ.diff(snapshots.get(before).documents(), snapshots.get(after).documents()));
    }

    private StoredVersion load(String bundle, long version) {
        Limits.bundleName(bundle);
        return storage.load(bundle, OptionalLong.of(version))
                .orElseThrow(() -> new VersionNotFoundException(bundle, version));
    }

    /** Same as {@link #restore(String, long, long, Commit)} without an author or a message. */
    public long restore(String bundle, long version, long expectedVersion) {
        return restore(bundle, version, expectedVersion, Commit.none());
    }

    /**
     * Saves the content of an old version as a new version. Nothing is undone, so a restore can be undone too. The limits
     * of the {@link Builder} do not apply, because the content has been saved before.
     *
     * @param expectedVersion the version the caller believes to be the latest
     * @return the new version
     * @throws VersionConflictException if the bundle is at another version; nothing is saved
     * @throws VersionNotFoundException if the old version does not exist or was removed by retention
     */
    public long restore(String bundle, long version, long expectedVersion, Commit commit) {
        Edit edit = Edit.replace(encode(read(bundle, version).documents()));
        return write(bundle, expectedVersion, edit, SizeLimits.HIGHEST, commit);
    }

    /** Removes the versions that {@code retention} does not keep and returns how many there were. */
    public int prune(String bundle, Retention retention) {
        Limits.bundleName(bundle);
        if (retention == null) {
            throw new IllegalArgumentException("retention must not be null");
        }
        return storage.prune(bundle, Expiry.cutoff(retention, clock.instant()));
    }

    /**
     * Returns a view that works inside the caller's transaction. It never commits, rolls back or closes the
     * connection, and must not be used by several threads.
     *
     * <p>Saving and pruning need auto-commit off and an isolation level below {@code SERIALIZABLE}; otherwise
     * they throw {@link IllegalStateException}. At {@code REPEATABLE READ}, roll back after a
     * {@link VersionConflictException}.
     *
     * <p>With {@link #inMemory()} the connection is ignored and may be null: a save takes effect at once, and rolling
     * back does not undo it.
     *
     * @throws UnsupportedOperationException if a storage of your own does not support it
     */
    public Naite on(Connection connection) {
        return new Naite(storage.on(connection), clock, retention, limits, latestTexts);
    }

    private long write(String bundle, long expectedVersion, Edit edit, SizeLimits limits, Commit commit) {
        Limits.bundleName(bundle);
        Limits.commit(commit);
        if (expectedVersion < 0) {
            throw new IllegalArgumentException("expected version must not be negative");
        }
        return named(bundle, () -> {
            storage.write(bundle, expectedVersion, edit.hint(false), session -> {
                Instant now = clock.instant();
                return VersionWriter.save(session, edit, limits, commit, cutoff(now), now);
            });
            return expectedVersion + 1;
        });
    }

    /** Adds the name of the bundle to failures that are found where only its rows are known. */
    private <R> R named(String bundle, Supplier<R> work) {
        try {
            return work.get();
        } catch (CorruptedVersionException e) {
            storage.forget(bundle); // Someone may put the rows right.
            latestTexts.forget(bundle); // It would hide the damage that was just found.
            throw new CorruptedVersionException(bundle, e);
        } catch (NewerFormatException e) {
            throw new NewerFormatException(bundle, e);
        }
    }

    private Optional<Cutoff> cutoff(Instant now) {
        return retention.map(kept -> Expiry.cutoff(kept, now));
    }

    private static Map<String, byte[]> encode(Map<String, String> documents) {
        return encode(documents, (key, text) -> {});
    }

    /**
     * Reads the map of a caller once, because it may change meanwhile, and only up to the first document that does not fit.
     *
     * @param texts receives each key and text that was encoded
     */
    private static Map<String, byte[]> encode(Map<String, String> documents, BiConsumer<String, String> texts) {
        if (documents == null) {
            throw new IllegalArgumentException("documents must not be null");
        }
        Map<String, byte[]> encoded = new LinkedHashMap<>();
        long bytes = 0;
        for (Map.Entry<String, String> document : documents.entrySet()) {
            String key = document.getKey();
            String text = document.getValue();
            Limits.documentKey(key);
            byte[] textBytes = Limits.documentText(key, text);
            byte[] replaced = encoded.put(key, textBytes);
            bytes += textBytes.length - (replaced == null ? 0 : replaced.length);
            Limits.bundleSize(bytes);
            texts.accept(key, text);
        }
        return encoded;
    }

    public static final class Builder {

        private static final long DEFAULT_HEAD_CACHE_BYTES = 16L << 20;

        private BundleStorage storage;
        private Clock clock = Clock.systemUTC();
        private Optional<Retention> retention = Optional.empty();
        private SizeLimits limits = SizeLimits.HIGHEST;
        private long textCacheBytes = DEFAULT_HEAD_CACHE_BYTES / 2;

        private Builder(BundleStorage storage) {
            if (storage == null) {
                throw new IllegalArgumentException("storage must not be null");
            }
            this.storage = storage;
        }

        /** Where version times come from. The default is the system clock. */
        public Builder clock(Clock clock) {
            if (clock == null) {
                throw new IllegalArgumentException("clock must not be null");
            }
            this.clock = clock;
            return this;
        }

        /** Prunes the bundle in the same transaction after each save. By default nothing is removed. */
        public Builder retention(Retention retention) {
            if (retention == null) {
                throw new IllegalArgumentException("retention must not be null");
            }
            this.retention = Optional.of(retention);
            return this;
        }

        /**
         * Refuses to save or compare a new or changed document that is longer than this in UTF-8. The default of 16 MiB is
         * also the highest value. Lower it if people you do not trust send you documents. Documents that are stored
         * already can still be read and restored.
         */
        public Builder maxDocumentBytes(int bytes) {
            this.limits = new SizeLimits(bytes, limits.bundleBytes());
            return this;
        }

        /**
         * Refuses to save or compare a bundle whose documents together are longer than this in UTF-8. The default of
         * 64 MiB is also the highest value. A bundle that is longer already may still get shorter.
         */
        public Builder maxBundleBytes(long bytes) {
            this.limits = new SizeLimits(limits.documentBytes(), bytes);
            return this;
        }

        /**
         * How much memory to use to remember the latest versions of the bundles that were used last. The default is
         * 16 MiB, and 0 turns it off. A latest version that is remembered need not be sent and decompressed again, which
         * makes saving and reading faster. The database still decides what the latest version is, so other servers may
         * write too.
         */
        public Builder headCacheBytes(long bytes) {
            if (bytes < 0) {
                throw new IllegalArgumentException("the size of the head cache must not be negative");
            }
            // Half for reading, which needs the text, and half for saving, which needs the documents as they are stored.
            this.textCacheBytes = bytes / 2;
            this.storage = storage.withHeadCache(bytes - textCacheBytes);
            return this;
        }

        public Naite build() {
            return new Naite(
                    storage, clock, retention, limits, new RecentlyUsed<>(textCacheBytes, KnownText::bytes));
        }
    }
}
