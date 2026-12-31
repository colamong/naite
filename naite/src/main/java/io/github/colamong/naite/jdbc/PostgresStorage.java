package io.github.colamong.naite.jdbc;

import io.github.colamong.naite.Commit;
import io.github.colamong.naite.CorruptedVersionException;
import io.github.colamong.naite.StorageException;
import io.github.colamong.naite.VersionConflictException;
import io.github.colamong.naite.VersionInfo;
import io.github.colamong.naite.internal.RecentlyUsed;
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
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.function.Function;
import javax.sql.DataSource;

/** Keeps versions in PostgreSQL. */
public final class PostgresStorage implements BundleStorage {

    static final String SERIALIZATION_FAILURE = "40001";
    private static final String NOT_NULL_VIOLATION = "23502";

    private static final char HEAD = 'b';
    private static final char DOCUMENT = 'd';
    private static final char HISTORY = 'h';

    private static final String HEAD_ROWS = """

            SELECT 'b' AS kind, head_version AS number, head_hash AS hash, NULL::bytea AS content,
                   NULL AS doc_key, next_doc_id AS size, head_created_at AS created_at, head_author AS author,
                   head_message AS message, undo_count, undo_bytes, NULL::boolean AS keyframe,
                   id
              FROM bundle
            UNION ALL
            SELECT 'd', doc_id, content_hash, content, doc_key, content_size, NULL, NULL, NULL, NULL, NULL, NULL, NULL
              FROM naite_head
             WHERE bundle_id = (SELECT id FROM bundle)""";

    private static final String LOAD_LATEST =
            "WITH bundle AS MATERIALIZED (SELECT * FROM naite_bundle WHERE name = ?)" + HEAD_ROWS;

    /** Leaves out the documents if the latest version is the one that is known. */
    private static final String LOAD_LATEST_UNLESS_KNOWN = LOAD_LATEST + """
             AND NOT EXISTS (SELECT FROM bundle
                              WHERE id = ? AND head_version = ? AND head_created_at = ? AND head_hash = ?)""";

    /**
     * One statement, because at READ COMMITTED two statements can see two different latest versions.
     * It starts at the nearest keyframe, or at the latest documents if there is none. Without the version there is no
     * bundle either, so that nothing is sent that would not be used.
     */
    private static final String LOAD_OLD = """
            WITH bundle AS MATERIALIZED (
                SELECT * FROM naite_bundle
                 WHERE name = ?
                   AND (head_version = ?
                        OR head_version > ?
                           AND EXISTS (SELECT FROM naite_history WHERE bundle_id = naite_bundle.id AND version <= ?))
            ), keyframe AS MATERIALIZED (
                SELECT version FROM naite_history
                 WHERE bundle_id = (SELECT id FROM bundle) AND version >= ? AND keyframe
                 ORDER BY version LIMIT 1
            )""" + HEAD_ROWS + """
             AND NOT EXISTS (SELECT FROM keyframe)
            UNION ALL
            SELECT 'h', version, state_hash, payload, NULL, NULL, created_at, author, message, NULL, NULL, keyframe, NULL
              FROM naite_history
             WHERE bundle_id = (SELECT id FROM bundle) AND version >= ?
               AND version <= COALESCE((SELECT version FROM keyframe), 9223372036854775807)""";

    /** Adding up the sizes does not read the payloads. The first row is always there, however large it is. */
    private static final String OLD_ROWS = """
            SELECT version, state_hash, payload, created_at, author, message, keyframe
              FROM (SELECT *, row_number() OVER newest_first AS row,
                           sum(octet_length(payload)) OVER newest_first AS bytes
                      FROM naite_history
                     WHERE bundle_id = (SELECT id FROM naite_bundle WHERE name = ?) AND version <= ?
                    WINDOW newest_first AS (ORDER BY version DESC)
                     ORDER BY version DESC
                     LIMIT ?) AS part
             WHERE row = 1 OR bytes <= ?
             ORDER BY version DESC""";

    /** No part of the history is larger, unless it is a single row. */
    private static final long PART_BYTES = 4L * 1024 * 1024;

    private static final String VERSIONS = """
            SELECT head_version AS version, head_created_at AS created_at, head_author AS author,
                   head_message AS message
              FROM naite_bundle
             WHERE name = ? AND head_version <= ?
            UNION ALL
            (SELECT version, created_at, author, message
               FROM naite_history
              WHERE bundle_id = (SELECT id FROM naite_bundle WHERE name = ?) AND version <= ?
              ORDER BY version DESC
              LIMIT ?)
             ORDER BY version DESC
             LIMIT ?""";

    private static final String BUNDLES = "SELECT name FROM naite_bundle WHERE name > ? ORDER BY name LIMIT ?";

    private final Transactions transactions;
    private final RecentlyUsed<KnownHead> cache;
    /** Where damage is reported: the cache of the storage that this one was made from by {@link #on}, or its own. */
    private final RecentlyUsed<KnownHead> outerCache;

    /** Remembers no versions, unless {@link #withHeadCache} asks for it. */
    public PostgresStorage(DataSource dataSource) {
        if (dataSource == null) {
            throw new IllegalArgumentException("data source must not be null");
        }
        this.transactions = Transactions.owned(dataSource);
        this.cache = cache(0);
        this.outerCache = cache;
    }

    private PostgresStorage(
            Transactions transactions, RecentlyUsed<KnownHead> cache, RecentlyUsed<KnownHead> outerCache) {
        this.transactions = transactions;
        this.cache = cache;
        this.outerCache = outerCache;
    }

    private static RecentlyUsed<KnownHead> cache(long maxBytes) {
        return new RecentlyUsed<>(maxBytes, KnownHead::bytes);
    }

    /** Has no effect inside a transaction of the caller: nobody else may see what it saved before it commits. */
    @Override
    public BundleStorage withHeadCache(long maxBytes) {
        if (!transactions.commits()) {
            return this;
        }
        RecentlyUsed<KnownHead> resized = cache(maxBytes);
        return new PostgresStorage(transactions, resized, resized);
    }

    @Override
    public void forget(String bundle) {
        outerCache.forget(bundle);
    }

    @Override
    public BundleStorage on(Connection connection) {
        if (connection == null) {
            throw new IllegalArgumentException("connection must not be null");
        }
        return new PostgresStorage(Transactions.joined(connection), cache(0), outerCache);
    }

    @Override
    public void write(String bundle, long expectedVersion, ContentHint hint, Function<WriteSession, HeadUpdate> work) {
        KnownHead known = hint.stored() ? null : cache.get(bundle);
        if (known != null
                && known.head().version() == expectedVersion
                && writeWithoutReading(bundle, known, work)) {
            return;
        }
        try {
            KnownHead saved = transactions.write(connection -> {
                PostgresSession session = expectedVersion == 0
                        ? PostgresSession.create(connection, bundle)
                        : lock(connection, bundle, expectedVersion, hint);
                HeadUpdate update = work.apply(session);
                session.apply(update, transactions.commits());
                KnownHead before = session.before();
                return known != null && known.isSameVersionAs(before.id(), before.head())
                        ? before.with(known).after(update)
                        : before.after(update);
            });
            cache.put(bundle, saved);
        } catch (SQLException e) {
            throw new StorageException(bundle, "cannot save the bundle", e);
        }
    }

    /**
     * Saves on top of a version that is known, in one round trip.
     *
     * @return false if nothing was saved; the usual way finds out what is wrong, if anything is
     */
    private boolean writeWithoutReading(
            String bundle, KnownHead known, Function<WriteSession, HeadUpdate> work) {
        HeadUpdate update;
        try {
            update = work.apply(known);
        } catch (RuntimeException e) {
            return false; // The version may be out of date, so this need not be the failure to report.
        }
        cache.forget(bundle);
        try {
            Transactions.Work<Boolean> save = connection -> PostgresSession.replaceHead(
                    connection, bundle, known.id(), known.head(), update, !connection.getAutoCommit());
            boolean pruning = update.cutoff().isPresent(); // It takes a second statement.
            boolean saved = pruning ? transactions.write(save) : transactions.single(save);
            if (saved) {
                cache.put(bundle, known.after(update));
            }
            return saved;
        } catch (SQLException e) {
            if (SERIALIZATION_FAILURE.equals(e.getSQLState()) || NOT_NULL_VIOLATION.equals(e.getSQLState())) {
                return false;
            }
            throw new StorageException(bundle, "cannot save the bundle", e);
        }
    }

    private static PostgresSession lock(
            Connection connection, String bundle, long expectedVersion, ContentHint hint) throws SQLException {
        PostgresSession session;
        try {
            session = PostgresSession.lock(connection, bundle, hint)
                    .orElseThrow(() -> new VersionConflictException(bundle, expectedVersion, 0));
        } catch (SQLException e) {
            throw conflictOr(e, bundle, expectedVersion);
        }
        if (session.head().version() != expectedVersion) {
            throw new VersionConflictException(bundle, expectedVersion, session.head().version());
        }
        return session;
    }

    /** At REPEATABLE READ the database refuses to touch a bundle row that changed after the snapshot. */
    static SQLException conflictOr(SQLException e, String bundle, long expectedVersion) {
        if (SERIALIZATION_FAILURE.equals(e.getSQLState())) {
            throw new VersionConflictException(bundle, expectedVersion, e);
        }
        return e;
    }

    @Override
    public Optional<StoredVersion> load(String bundle, OptionalLong version) {
        try {
            return version.isPresent() ? loadOld(bundle, version.getAsLong()) : loadLatest(bundle);
        } catch (SQLException e) {
            throw new StorageException(bundle, "cannot read the bundle", e);
        }
    }

    private Optional<StoredVersion> loadLatest(String bundle) throws SQLException {
        KnownHead cached = cache.get(bundle);
        KnownHead known = cached != null && cached.isComplete() ? cached : null;
        String sql = known == null ? LOAD_LATEST : LOAD_LATEST_UNLESS_KNOWN;
        Rows rows = transactions.single(connection -> {
            try (PreparedStatement statement = connection.prepareStatement(sql)) {
                Parameters parameters = new Parameters(statement);
                parameters.add(bundle);
                if (known != null) {
                    parameters.add(known.id());
                    PostgresSession.addIdentity(parameters, known.head());
                }
                try (ResultSet result = statement.executeQuery()) {
                    return rows(result);
                }
            }
        });
        if (rows.head() == null) {
            cache.forget(bundle);
            return Optional.empty();
        }
        if (known != null && known.isSameVersionAs(rows.id(), rows.head())) {
            return Optional.of(new StoredVersion(rows.head(), known.documents(), List.of()));
        }
        cache.put(bundle, KnownHead.of(rows.id(), rows.head(), rows.docs()));
        return Optional.of(new StoredVersion(rows.head(), rows.docs(), List.of()));
    }

    private Optional<StoredVersion> loadOld(String bundle, long version) throws SQLException {
        Rows rows = transactions.single(connection -> {
            try (PreparedStatement statement = connection.prepareStatement(LOAD_OLD)) {
                Parameters parameters = new Parameters(statement);
                parameters.add(bundle);
                for (int i = 0; i < 5; i++) {
                    parameters.add(version);
                }
                try (ResultSet result = statement.executeQuery()) {
                    return rows(result);
                }
            }
        });
        if (rows.head() == null) {
            return Optional.empty();
        }
        List<HistoryRow> history = rows.history();
        history.sort(Comparator.comparingLong(HistoryRow::version).reversed());
        long oldest = history.isEmpty() ? rows.head().version() : history.getLast().version();
        if (version != oldest) {
            throw missing(version);
        }
        return Optional.of(new StoredVersion(rows.head(), rows.docs(), history));
    }

    /** For when an older version is still there: pruning would have removed that one first. */
    private static CorruptedVersionException missing(long version) {
        return new CorruptedVersionException("version " + version + " is missing from the history");
    }

    /** What a query returned. Without a bundle, the head is null. */
    private record Rows(long id, Head head, List<HeadContent> docs, List<HistoryRow> history) {}

    private static Rows rows(ResultSet result) throws SQLException {
        long id = 0;
        Head head = null;
        List<HeadContent> headDocs = new ArrayList<>();
        List<HistoryRow> rows = new ArrayList<>();
        while (result.next()) {
            byte[] content = result.getBytes("content");
            switch (result.getString("kind").charAt(0)) {
                case HEAD -> {
                    id = result.getLong("id");
                    head = new Head(
                            result.getLong("number"),
                            instant(result, "created_at"),
                            result.getBytes("hash"),
                            commit(result, "author", "message"),
                            result.getInt("size"),
                            result.getInt("undo_count"),
                            result.getLong("undo_bytes"));
                }
                case DOCUMENT -> headDocs.add(new HeadContent(
                        new HeadDoc(
                                result.getInt("number"),
                                result.getString("doc_key"),
                                result.getBytes("hash"),
                                result.getInt("size"),
                                content.length),
                        content));
                case HISTORY -> rows.add(historyRow(result, "number", "hash", "content"));
                default -> throw new IllegalStateException("unknown row kind");
            }
        }
        return new Rows(id, head, headDocs, rows);
    }

    private static HistoryRow historyRow(ResultSet result, String version, String hash, String payload)
            throws SQLException {
        return new HistoryRow(
                result.getLong(version),
                instant(result, "created_at"),
                result.getBytes(hash),
                commit(result, "author", "message"),
                result.getBoolean("keyframe"),
                result.getBytes(payload));
    }

    @Override
    public List<HistoryRow> history(String bundle, long fromVersion, int limit) {
        List<HistoryRow> rows;
        try {
            rows = transactions.single(connection -> {
                try (PreparedStatement statement = connection.prepareStatement(OLD_ROWS)) {
                    statement.setString(1, bundle);
                    statement.setLong(2, fromVersion);
                    statement.setInt(3, limit);
                    statement.setLong(4, PART_BYTES);
                    try (ResultSet result = statement.executeQuery()) {
                        List<HistoryRow> read = new ArrayList<>();
                        while (result.next()) {
                            read.add(historyRow(result, "version", "state_hash", "payload"));
                        }
                        return List.copyOf(read);
                    }
                }
            });
        } catch (SQLException e) {
            throw new StorageException(bundle, "cannot read the bundle", e);
        }
        if (!rows.isEmpty() && rows.getFirst().version() != fromVersion) {
            throw missing(fromVersion);
        }
        return rows;
    }

    @Override
    public List<VersionInfo> versions(String bundle, long fromVersion, int limit) {
        try {
            return transactions.single(connection -> {
                try (PreparedStatement statement = connection.prepareStatement(VERSIONS)) {
                    statement.setString(1, bundle);
                    statement.setLong(2, fromVersion);
                    statement.setString(3, bundle);
                    statement.setLong(4, fromVersion);
                    statement.setInt(5, limit);
                    statement.setInt(6, limit);
                    List<VersionInfo> versions = new ArrayList<>();
                    try (ResultSet result = statement.executeQuery()) {
                        while (result.next()) {
                            Commit commit = commit(result, "author", "message");
                            versions.add(new VersionInfo(
                                    result.getLong("version"),
                                    instant(result, "created_at"),
                                    commit.author(),
                                    commit.message()));
                        }
                    }
                    return List.copyOf(versions);
                }
            });
        } catch (SQLException e) {
            throw new StorageException(bundle, "cannot list the versions", e);
        }
    }

    @Override
    public List<String> bundles(String after, int limit) {
        try {
            return transactions.single(connection -> {
                try (PreparedStatement statement = connection.prepareStatement(BUNDLES)) {
                    statement.setString(1, after);
                    statement.setInt(2, limit);
                    List<String> names = new ArrayList<>();
                    try (ResultSet result = statement.executeQuery()) {
                        while (result.next()) {
                            names.add(result.getString("name"));
                        }
                    }
                    return List.copyOf(names);
                }
            });
        } catch (SQLException e) {
            throw new StorageException("cannot list the bundles", e);
        }
    }

    @Override
    public int prune(String bundle, Cutoff cutoff) {
        try {
            return transactions.write(connection ->
                    PostgresSession.prune(connection, bundle, cutoff, transactions.commits()));
        } catch (SQLException e) {
            throw new StorageException(bundle, "cannot prune the bundle", e);
        }
    }

    static Instant instant(ResultSet result, String column) throws SQLException {
        return result.getObject(column, OffsetDateTime.class).toInstant();
    }

    static Commit commit(ResultSet result, String author, String message) throws SQLException {
        return new Commit(Optional.ofNullable(result.getString(author)), Optional.ofNullable(result.getString(message)));
    }
}
