package io.github.colamong.naite.jdbc;

import io.github.colamong.naite.Commit;
import io.github.colamong.naite.Retention;
import io.github.colamong.naite.StorageException;
import io.github.colamong.naite.VersionConflictException;
import io.github.colamong.naite.internal.Expiry;
import io.github.colamong.naite.spi.Head;
import io.github.colamong.naite.spi.HeadContent;
import io.github.colamong.naite.spi.HeadDoc;
import io.github.colamong.naite.spi.HeadUpdate;
import io.github.colamong.naite.spi.HistoryRow;
import io.github.colamong.naite.spi.WriteSession;
import java.sql.Array;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** One write. The bundle row is locked, or does not exist yet. */
final class PostgresSession implements WriteSession {

    private static final String LOCK = """
            SELECT id, head_version, head_created_at, head_hash, head_author, head_message, next_doc_id,
                   undo_count, undo_bytes, current_setting('transaction_isolation') = 'serializable' AS serializable
              FROM naite_bundle
             WHERE name = ?
               FOR UPDATE""";

    private static final String DOCS = """
            SELECT doc_id, doc_key, content_hash, content_size, octet_length(content) AS stored_size
              FROM naite_head
             WHERE bundle_id = ?
             ORDER BY doc_id""";

    private static final String CONTENTS =
            "SELECT doc_id, content FROM naite_head WHERE bundle_id = ? AND doc_id = ANY (?)";

    private static final String CREATE_BUNDLE = """
            INSERT INTO naite_bundle (head_version, head_created_at, head_hash, head_author, head_message,
                                      next_doc_id, undo_count, undo_bytes, name)
            VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
            ON CONFLICT (name) DO NOTHING
            RETURNING id""";

    private static final String CURRENT_VERSION = "SELECT head_version FROM naite_bundle WHERE name = ?";

    private static final String UPDATE_BUNDLE = """
            UPDATE naite_bundle
               SET head_version = ?, head_created_at = ?, head_hash = ?, head_author = ?, head_message = ?,
                   next_doc_id = ?, undo_count = ?, undo_bytes = ?
             WHERE id = ?""";

    private static final String INSERT_HISTORY = """
            INSERT INTO naite_history (bundle_id, version, created_at, state_hash, author, message, keyframe, payload)
            VALUES (?, ?, ?, ?, ?, ?, ?, ?)""";

    private static final String INSERT_DOC = """
            INSERT INTO naite_head (content_hash, content_size, content, bundle_id, doc_id, doc_key)
            VALUES (?, ?, ?, ?, ?, ?)""";

    private static final String UPDATE_DOC = """
            UPDATE naite_head SET content_hash = ?, content_size = ?, content = ? WHERE bundle_id = ? AND doc_id = ?""";

    private static final String DELETE_DOCS = "DELETE FROM naite_head WHERE bundle_id = ? AND doc_id = ANY (?)";

    /** Versions and times grow together, so everything to delete is older than the first version to keep. */
    private static final String PRUNE = """
            DELETE FROM naite_history
             WHERE bundle_id = ?
               AND version < GREATEST(?, COALESCE((SELECT version FROM naite_history
                                                    WHERE bundle_id = ? AND created_at >= ?
                                                    ORDER BY version LIMIT 1), ?))""";

    private final Connection connection;
    private final String bundle;
    private Long id;
    private Head head;

    private PostgresSession(Connection connection, String bundle, Long id, Head head) {
        this.connection = connection;
        this.bundle = bundle;
        this.id = id;
        this.head = head;
    }

    /** Starts a bundle. It is inserted by {@link #apply}, which fails if someone else was faster. */
    static PostgresSession create(Connection connection, String bundle) throws SQLException {
        refuseSerializable(connection.getTransactionIsolation() == Connection.TRANSACTION_SERIALIZABLE);
        return new PostgresSession(connection, bundle, null, Head.NEW);
    }

    /** Waits for other writers and returns nothing if the bundle does not exist. */
    static Optional<PostgresSession> lock(Connection connection, String bundle) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(LOCK)) {
            statement.setString(1, bundle);
            try (ResultSet result = statement.executeQuery()) {
                if (!result.next()) {
                    return Optional.empty();
                }
                refuseSerializable(result.getBoolean("serializable"));
                Head head = new Head(
                        result.getLong("head_version"),
                        PostgresStorage.instant(result, "head_created_at"),
                        result.getBytes("head_hash"),
                        PostgresStorage.commit(result, "head_author", "head_message"),
                        result.getInt("next_doc_id"),
                        result.getInt("undo_count"),
                        result.getLong("undo_bytes"));
                return Optional.of(new PostgresSession(connection, bundle, result.getLong("id"), head));
            }
        }
    }

    private static void refuseSerializable(boolean serializable) {
        if (serializable) {
            throw new IllegalStateException(
                    "saving and pruning do not support SERIALIZABLE, whose failures look like version conflicts");
        }
    }

    @Override
    public Head head() {
        return head;
    }

    /** A statement of its own: joined with the lock, it could see the documents from before the wait. */
    @Override
    public List<HeadDoc> docs() {
        if (id == null) {
            return List.of();
        }
        try (PreparedStatement statement = connection.prepareStatement(DOCS)) {
            statement.setLong(1, id);
            List<HeadDoc> docs = new ArrayList<>();
            try (ResultSet result = statement.executeQuery()) {
                while (result.next()) {
                    docs.add(new HeadDoc(
                            result.getInt("doc_id"),
                            result.getString("doc_key"),
                            result.getBytes("content_hash"),
                            result.getInt("content_size"),
                            result.getInt("stored_size")));
                }
            }
            return docs;
        } catch (SQLException e) {
            throw new StorageException("cannot read the latest documents", e);
        }
    }

    @Override
    public Map<Integer, byte[]> contents(Collection<Integer> docIds) {
        Map<Integer, byte[]> contents = new HashMap<>();
        if (docIds.isEmpty()) {
            return contents;
        }
        try (PreparedStatement statement = connection.prepareStatement(CONTENTS)) {
            statement.setLong(1, id);
            statement.setArray(2, integers(docIds));
            try (ResultSet result = statement.executeQuery()) {
                while (result.next()) {
                    contents.put(result.getInt("doc_id"), result.getBytes("content"));
                }
            }
            return contents;
        } catch (SQLException e) {
            throw new StorageException("cannot read the latest documents", e);
        }
    }

    @Override
    public void apply(HeadUpdate update) {
        try {
            if (id == null) {
                id = createBundle(update.head());
            } else {
                updateBundle(update.head());
            }
            if (update.superseded().isPresent()) {
                insertHistory(update.superseded().get());
            }
            deleteDocs(update.removals());
            int firstNewId = head.nextDocId();
            writeDocs(update.upserts().stream().filter(doc -> doc.doc().id() >= firstNewId).toList(), INSERT_DOC, true);
            writeDocs(update.upserts().stream().filter(doc -> doc.doc().id() < firstNewId).toList(), UPDATE_DOC, false);
            head = update.head();
        } catch (SQLException e) {
            throw new StorageException("cannot write the new version", e);
        }
    }

    private long createBundle(Head next) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(CREATE_BUNDLE)) {
            setHead(statement, next);
            statement.setString(9, bundle);
            try (ResultSet result = statement.executeQuery()) {
                if (result.next()) {
                    return result.getLong("id");
                }
            }
        } catch (SQLException e) {
            throw PostgresStorage.conflictOr(e, bundle, 0);
        }
        throw new VersionConflictException(bundle, 0, currentVersion());
    }

    /** The version of a bundle that someone else created, or 0 if it is gone again. */
    private long currentVersion() throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(CURRENT_VERSION)) {
            statement.setString(1, bundle);
            try (ResultSet result = statement.executeQuery()) {
                return result.next() ? result.getLong("head_version") : 0;
            }
        }
    }

    private void updateBundle(Head next) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(UPDATE_BUNDLE)) {
            setHead(statement, next);
            statement.setLong(9, id);
            statement.executeUpdate();
        }
    }

    private static void setHead(PreparedStatement statement, Head next) throws SQLException {
        statement.setLong(1, next.version());
        statement.setObject(2, timestamp(next.createdAt()));
        statement.setBytes(3, next.stateHash());
        setCommit(statement, 4, next.commit());
        statement.setInt(6, next.nextDocId());
        statement.setInt(7, next.undoCount());
        statement.setLong(8, next.undoBytes());
    }

    private void insertHistory(HistoryRow row) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(INSERT_HISTORY)) {
            statement.setLong(1, id);
            statement.setLong(2, row.version());
            statement.setObject(3, timestamp(row.createdAt()));
            statement.setBytes(4, row.stateHash());
            setCommit(statement, 5, row.commit());
            statement.setBoolean(7, row.keyframe());
            statement.setBytes(8, row.payload());
            statement.executeUpdate();
        }
    }

    private void deleteDocs(List<Integer> docIds) throws SQLException {
        if (docIds.isEmpty()) {
            return;
        }
        try (PreparedStatement statement = connection.prepareStatement(DELETE_DOCS)) {
            statement.setLong(1, id);
            statement.setArray(2, integers(docIds));
            statement.executeUpdate();
        }
    }

    private void writeDocs(List<HeadContent> docs, String sql, boolean withKey) throws SQLException {
        if (docs.isEmpty()) {
            return;
        }
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            for (HeadContent doc : docs) {
                statement.setBytes(1, doc.doc().hash());
                statement.setInt(2, doc.doc().size());
                statement.setBytes(3, doc.content());
                statement.setLong(4, id);
                statement.setInt(5, doc.doc().id());
                if (withKey) {
                    statement.setString(6, doc.doc().key());
                }
                statement.addBatch();
            }
            statement.executeBatch();
        }
    }

    @Override
    public int prune(Retention retention, Instant now) {
        long latest = head.version();
        long firstKeptByCount =
                retention.count().isPresent() ? latest - retention.count().getAsInt() + 1 : 0;
        try (PreparedStatement statement = connection.prepareStatement(PRUNE)) {
            statement.setLong(1, id);
            statement.setLong(2, firstKeptByCount);
            statement.setLong(3, id);
            statement.setObject(4, timestamp(Expiry.oldestKept(retention, now)));
            statement.setLong(5, latest);
            return statement.executeUpdate();
        } catch (SQLException e) {
            throw new StorageException("cannot prune the bundle", e);
        }
    }

    private Array integers(Collection<Integer> values) throws SQLException {
        return connection.createArrayOf("integer", values.toArray());
    }

    private static void setCommit(PreparedStatement statement, int index, Commit commit) throws SQLException {
        statement.setString(index, commit.author().orElse(null));
        statement.setString(index + 1, commit.message().orElse(null));
    }

    private static OffsetDateTime timestamp(Instant instant) {
        return instant.atOffset(ZoneOffset.UTC);
    }
}
