package io.github.colamong.naite.jdbc;

import io.github.colamong.naite.Commit;
import io.github.colamong.naite.Retention;
import io.github.colamong.naite.StorageException;
import io.github.colamong.naite.VersionConflictException;
import io.github.colamong.naite.internal.Expiry;
import io.github.colamong.naite.spi.ContentHint;
import io.github.colamong.naite.spi.Head;
import io.github.colamong.naite.spi.HeadContent;
import io.github.colamong.naite.spi.HeadDoc;
import io.github.colamong.naite.spi.HeadUpdate;
import io.github.colamong.naite.spi.HistoryRow;
import io.github.colamong.naite.spi.WriteSession;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

/** One write. The bundle row is locked, or does not exist yet. */
final class PostgresSession implements WriteSession {

    private static final String LOCK = """
            SELECT id, head_version, head_created_at, head_hash, head_author, head_message, next_doc_id,
                   undo_count, undo_bytes, current_setting('transaction_isolation') = 'serializable' AS serializable
              FROM naite_bundle
             WHERE name = ?
               FOR UPDATE""";

    /**
     * The latest documents, with the content of those that will be replaced.
     * A statement of its own: joined with the lock, it could see the documents from before the wait.
     */
    private static final String DOCS = """
            SELECT doc_id, doc_key, content_hash, content_size, octet_length(content) AS stored_size,
                   CASE WHEN (? OR hint.key IS NOT NULL) AND hint.hash IS DISTINCT FROM content_hash
                        THEN content END AS content
              FROM naite_head
              LEFT JOIN unnest(?::text[], ?::bytea[]) AS hint (key, hash) ON hint.key = doc_key
             WHERE bundle_id = (SELECT id FROM naite_bundle WHERE name = ?)
             ORDER BY doc_id""";

    /** Both statements travel to the database and back once. */
    private static final String LOCK_AND_DOCS = LOCK + ";" + DOCS;

    /** With more documents than this, one more round trip costs less than joining the hint could. */
    private static final int MAX_HINTS = 256;

    private static final String CONTENTS =
            "SELECT doc_id, content FROM naite_head WHERE bundle_id = ? AND doc_id = ANY (?)";

    /** One statement, so that a caller's transaction never keeps a bundle without its documents. */
    private static final String CREATE_BUNDLE = """
            WITH bundle AS (
                INSERT INTO naite_bundle (head_version, head_created_at, head_hash, head_author, head_message,
                                          next_doc_id, undo_count, undo_bytes, name)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
                ON CONFLICT (name) DO NOTHING
                RETURNING id
            ), added AS (
                INSERT INTO naite_head (bundle_id, doc_id, doc_key, content_hash, content_size, content)
                SELECT bundle.id, doc.*
                  FROM bundle, unnest(?::int[], ?::text[], ?::bytea[], ?::int[], ?::bytea[]) AS doc
            )
            SELECT id FROM bundle""";

    private static final String CURRENT_VERSION = "SELECT head_version FROM naite_bundle WHERE name = ?";

    /** Everything one new version changes, except for the first version. */
    private static final String REPLACE_HEAD = """
            WITH bundle AS (
                UPDATE naite_bundle
                   SET head_version = ?, head_created_at = ?, head_hash = ?, head_author = ?, head_message = ?,
                       next_doc_id = ?, undo_count = ?, undo_bytes = ?
                 WHERE id = ?
            ), removed AS (
                DELETE FROM naite_head WHERE bundle_id = ? AND doc_id = ANY (?)
            ), changed AS (
                UPDATE naite_head
                   SET content_hash = doc.hash, content_size = doc.size, content = doc.content
                  FROM unnest(?::int[], ?::bytea[], ?::int[], ?::bytea[]) AS doc (id, hash, size, content)
                 WHERE bundle_id = ? AND doc_id = doc.id
            ), added AS (
                INSERT INTO naite_head (bundle_id, doc_id, doc_key, content_hash, content_size, content)
                SELECT ?::bigint, * FROM unnest(?::int[], ?::text[], ?::bytea[], ?::int[], ?::bytea[])
            )
            INSERT INTO naite_history (bundle_id, version, created_at, state_hash, author, message, keyframe, payload)
            VALUES (?, ?, ?, ?, ?, ?, ?, ?)""";

    /**
     * Versions and times grow together, so everything to delete is older than the first version to keep. By age, that is
     * the version before the first one saved in time, because it was the latest until then.
     */
    private static final String PRUNE = """
            DELETE FROM naite_history
             WHERE bundle_id = ?
               AND version < GREATEST(?, COALESCE((SELECT version FROM naite_history
                                                    WHERE bundle_id = ? AND created_at >= ?
                                                    ORDER BY version LIMIT 1), ?) - 1)""";

    /** PostgreSQL knows no time before 4713 BC. */
    private static final Instant EARLIEST = Instant.parse("-4711-01-01T00:00:00Z");

    private final Connection connection;
    private final String bundle;
    private final boolean commits;
    private Long id;
    private Head head = Head.NEW;
    private final List<HeadDoc> docs = new ArrayList<>();
    /** The content that came with the lock, by document id. */
    private final Map<Integer, byte[]> hinted = new HashMap<>();

    /** @param commits whether the last statement ends the transaction */
    private PostgresSession(Connection connection, String bundle, boolean commits) {
        this.connection = connection;
        this.bundle = bundle;
        this.commits = commits;
    }

    /** Starts a bundle. It is inserted by {@link #apply}, which fails if someone else was faster. */
    static PostgresSession create(Connection connection, String bundle) throws SQLException {
        refuseSerializable(connection.getTransactionIsolation() == Connection.TRANSACTION_SERIALIZABLE);
        return new PostgresSession(connection, bundle, false);
    }

    /** Waits for other writers, then prunes. Returns 0 if the bundle does not exist. */
    static int prune(Connection connection, String bundle, Retention retention, Instant now) throws SQLException {
        PostgresSession session = new PostgresSession(connection, bundle, false);
        try (PreparedStatement statement = connection.prepareStatement(LOCK)) {
            statement.setString(1, bundle);
            try (ResultSet result = statement.executeQuery()) {
                if (!session.readHead(result)) {
                    return 0;
                }
            }
        }
        try (PreparedStatement statement = connection.prepareStatement(PRUNE)) {
            session.addPrune(new Parameters(statement), session.head, retention, now);
            return statement.executeUpdate();
        }
    }

    /** Waits for other writers and returns nothing if the bundle does not exist. */
    static Optional<PostgresSession> lock(Connection connection, String bundle, ContentHint hint, boolean commits)
            throws SQLException {
        PostgresSession session = new PostgresSession(connection, bundle, commits);
        boolean usesHint = hint.hashes().size() <= MAX_HINTS;
        Map<String, byte[]> hashes = usesHint ? hint.hashes() : Map.of();
        List<String> keys = List.copyOf(hashes.keySet());
        try (PreparedStatement statement = connection.prepareStatement(LOCK_AND_DOCS)) {
            Parameters parameters = new Parameters(statement);
            parameters.add(bundle);
            parameters.add(usesHint && hint.whole());
            parameters.addTexts(keys);
            parameters.addBytes(keys.stream().map(hashes::get));
            parameters.add(bundle);
            statement.execute();
            try (ResultSet result = statement.getResultSet()) {
                if (!session.readHead(result)) {
                    return Optional.empty();
                }
            }
            statement.getMoreResults();
            try (ResultSet result = statement.getResultSet()) {
                session.readDocs(result);
            }
            return Optional.of(session);
        }
    }

    private boolean readHead(ResultSet result) throws SQLException {
        if (!result.next()) {
            return false;
        }
        refuseSerializable(result.getBoolean("serializable"));
        id = result.getLong("id");
        head = new Head(
                result.getLong("head_version"),
                PostgresStorage.instant(result, "head_created_at"),
                result.getBytes("head_hash"),
                PostgresStorage.commit(result, "head_author", "head_message"),
                result.getInt("next_doc_id"),
                result.getInt("undo_count"),
                result.getLong("undo_bytes"));
        return true;
    }

    private void readDocs(ResultSet result) throws SQLException {
        while (result.next()) {
            HeadDoc doc = new HeadDoc(
                    result.getInt("doc_id"),
                    result.getString("doc_key"),
                    result.getBytes("content_hash"),
                    result.getInt("content_size"),
                    result.getInt("stored_size"));
            docs.add(doc);
            byte[] content = result.getBytes("content");
            if (content != null) {
                hinted.put(doc.id(), content);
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

    @Override
    public List<HeadDoc> docs() {
        return docs;
    }

    @Override
    public Map<Integer, byte[]> contents(Collection<Integer> docIds) {
        Map<Integer, byte[]> contents = new HashMap<>(hinted);
        List<Integer> missing =
                docIds.stream().filter(docId -> !hinted.containsKey(docId)).toList();
        if (missing.isEmpty()) {
            return contents;
        }
        try (PreparedStatement statement = connection.prepareStatement(CONTENTS)) {
            Parameters parameters = new Parameters(statement);
            parameters.add(id);
            parameters.addIntegers(missing.stream());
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
    public void apply(HeadUpdate update, Optional<Retention> retention, Instant now) {
        try {
            if (id == null) {
                createBundle(update); // Its only version is the latest, so there is nothing to prune.
            } else {
                replaceHead(update, retention, now);
            }
        } catch (SQLException e) {
            throw new StorageException("cannot write the new version", e);
        }
    }

    private void createBundle(HeadUpdate update) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(CREATE_BUNDLE)) {
            Parameters parameters = new Parameters(statement);
            addHead(parameters, update.head());
            parameters.add(bundle);
            addInserts(parameters, update.upserts());
            try (ResultSet result = statement.executeQuery()) {
                if (result.next()) {
                    return;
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

    /** Sends the new version, the pruning and the commit together. If one of them fails, none takes effect. */
    private void replaceHead(HeadUpdate update, Optional<Retention> retention, Instant now) throws SQLException {
        String sql = REPLACE_HEAD + (retention.isPresent() ? ";" + PRUNE : "") + (commits ? ";COMMIT" : "");
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            Parameters parameters = new Parameters(statement);
            addHead(parameters, update.head());
            parameters.add(id);

            parameters.add(id);
            parameters.addIntegers(update.removals().stream());

            Set<Integer> existing = docs.stream().map(HeadDoc::id).collect(Collectors.toSet());
            List<HeadContent> changed = update.upserts().stream()
                    .filter(content -> existing.contains(content.doc().id()))
                    .toList();
            parameters.addIntegers(changed.stream().map(content -> content.doc().id()));
            addContents(parameters, changed);
            parameters.add(id);

            List<HeadContent> added = update.upserts().stream()
                    .filter(content -> !existing.contains(content.doc().id()))
                    .toList();
            parameters.add(id);
            addInserts(parameters, added);

            HistoryRow row = update.superseded().orElseThrow();
            parameters.add(id);
            parameters.add(row.version());
            parameters.add(row.createdAt());
            parameters.add(row.stateHash());
            addCommit(parameters, row.commit());
            parameters.add(row.keyframe());
            parameters.add(row.payload());

            if (retention.isPresent()) {
                addPrune(parameters, update.head(), retention.get(), now);
            }
            statement.execute();
        }
    }

    private static void addInserts(Parameters parameters, List<HeadContent> docs) throws SQLException {
        parameters.addIntegers(docs.stream().map(content -> content.doc().id()));
        parameters.addTexts(docs.stream().map(content -> content.doc().key()).toList());
        addContents(parameters, docs);
    }

    private static void addContents(Parameters parameters, List<HeadContent> docs) throws SQLException {
        parameters.addBytes(docs.stream().map(content -> content.doc().hash()));
        parameters.addIntegers(docs.stream().map(content -> content.doc().size()));
        parameters.addBytes(docs.stream().map(HeadContent::content));
    }

    private static void addHead(Parameters parameters, Head next) throws SQLException {
        parameters.add(next.version());
        parameters.add(next.createdAt());
        parameters.add(next.stateHash());
        addCommit(parameters, next.commit());
        parameters.add(next.nextDocId());
        parameters.add(next.undoCount());
        parameters.add(next.undoBytes());
    }

    private static void addCommit(Parameters parameters, Commit commit) throws SQLException {
        parameters.add(commit.author().orElse(null));
        parameters.add(commit.message().orElse(null));
    }

    private void addPrune(Parameters parameters, Head latest, Retention retention, Instant now) throws SQLException {
        Instant start = Expiry.start(retention, now);
        parameters.add(id);
        parameters.add(retention.count().isPresent() ? latest.version() - retention.count().getAsInt() + 1 : 0L);
        parameters.add(id);
        parameters.add(start.isBefore(EARLIEST) ? EARLIEST : start);
        parameters.add(Expiry.firstSavedSince(start, latest));
    }
}
