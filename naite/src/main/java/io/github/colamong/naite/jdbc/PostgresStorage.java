package io.github.colamong.naite.jdbc;

import io.github.colamong.naite.Commit;
import io.github.colamong.naite.CorruptedVersionException;
import io.github.colamong.naite.StorageException;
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

    private static final char HEAD = 'b';
    private static final char DOCUMENT = 'd';
    private static final char HISTORY = 'h';


    private static final String HEAD_ROWS = """

            SELECT 'b' AS kind, head_version AS number, head_hash AS hash, NULL::bytea AS content,
                   NULL AS doc_key, next_doc_id AS size, head_created_at AS created_at, head_author AS author,
                   head_message AS message, undo_count, undo_bytes, NULL::boolean AS keyframe
              FROM bundle
            UNION ALL
            SELECT 'd', doc_id, content_hash, content, doc_key, content_size, NULL, NULL, NULL, NULL, NULL, NULL
              FROM naite_head
             WHERE bundle_id = (SELECT id FROM bundle)""";

    private static final String LOAD_LATEST =
            "WITH bundle AS MATERIALIZED (SELECT * FROM naite_bundle WHERE name = ?)" + HEAD_ROWS;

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
            SELECT 'h', version, state_hash, payload, NULL, NULL, created_at, author, message, NULL, NULL, keyframe
              FROM naite_history
             WHERE bundle_id = (SELECT id FROM bundle) AND version >= ?
               AND version <= COALESCE((SELECT version FROM keyframe), 9223372036854775807)""";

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

    public PostgresStorage(DataSource dataSource) {
        if (dataSource == null) {
            throw new IllegalArgumentException("data source must not be null");
        }
        this.transactions = Transactions.owned(dataSource);
    }

    private PostgresStorage(Transactions transactions) {
        this.transactions = transactions;
    }

    @Override
    public BundleStorage on(Connection connection) {
        if (connection == null) {
            throw new IllegalArgumentException("connection must not be null");
        }
        return new PostgresStorage(Transactions.joined(connection));
    }

    @Override
    public void write(String bundle, long expectedVersion, ContentHint hint, Function<WriteSession, HeadUpdate> work) {
        try {
            transactions.write(connection -> {
                PostgresSession session = expectedVersion == 0
                        ? PostgresSession.create(connection, bundle)
                        : lock(connection, bundle, expectedVersion, hint);
                session.apply(work.apply(session), transactions.commits());
                return null;
            });
        } catch (SQLException e) {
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
            return transactions.read(connection -> {
                String sql = version.isPresent() ? LOAD_OLD : LOAD_LATEST;
                try (PreparedStatement statement = connection.prepareStatement(sql)) {
                    Parameters parameters = new Parameters(statement);
                    parameters.add(bundle);
                    if (version.isPresent()) {
                        for (int i = 0; i < 5; i++) {
                            parameters.add(version.getAsLong());
                        }
                    }
                    try (ResultSet result = statement.executeQuery()) {
                        return stored(result, version);
                    }
                }
            });
        } catch (SQLException e) {
            throw new StorageException(bundle, "cannot read the bundle", e);
        }
    }

    private static Optional<StoredVersion> stored(ResultSet result, OptionalLong version) throws SQLException {
        Head head = null;
        List<HeadContent> headDocs = new ArrayList<>();
        List<HistoryRow> rows = new ArrayList<>();
        while (result.next()) {
            byte[] content = result.getBytes("content");
            switch (result.getString("kind").charAt(0)) {
                case HEAD -> head = new Head(
                        result.getLong("number"),
                        instant(result, "created_at"),
                        result.getBytes("hash"),
                        commit(result, "author", "message"),
                        result.getInt("size"),
                        result.getInt("undo_count"),
                        result.getLong("undo_bytes"));
                case DOCUMENT -> headDocs.add(new HeadContent(
                        new HeadDoc(
                                result.getInt("number"),
                                result.getString("doc_key"),
                                result.getBytes("hash"),
                                result.getInt("size"),
                                content.length),
                        content));
                case HISTORY -> rows.add(new HistoryRow(
                        result.getLong("number"),
                        instant(result, "created_at"),
                        result.getBytes("hash"),
                        commit(result, "author", "message"),
                        result.getBoolean("keyframe"),
                        content));
                default -> throw new IllegalStateException("unknown row kind");
            }
        }
        if (head == null) {
            return Optional.empty();
        }
        rows.sort(Comparator.comparingLong(HistoryRow::version).reversed());
        long oldest = rows.isEmpty() ? head.version() : rows.getLast().version();
        if (version.isPresent() && version.getAsLong() != oldest) {
            // An older one is still there, and pruning would have removed that one first.
            throw new CorruptedVersionException("version " + version.getAsLong() + " is missing from the history");
        }
        return Optional.of(new StoredVersion(head, headDocs, rows));
    }

    @Override
    public List<VersionInfo> versions(String bundle, long fromVersion, int limit) {
        try {
            return transactions.read(connection -> {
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
            return transactions.read(connection -> {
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
