package io.github.colamong.naite.jdbc;

import io.github.colamong.naite.Commit;
import io.github.colamong.naite.StorageException;
import io.github.colamong.naite.VersionConflictException;
import io.github.colamong.naite.spi.ContentHint;
import io.github.colamong.naite.spi.Cutoff;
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
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/** One write. The bundle row is locked, or does not exist yet. */
final class PostgresSession implements WriteSession {

    /** Always one row, so that a refused isolation level shows even if there is no bundle. Then nothing is locked. */
    private static final String LOCK = """
            WITH bundle AS (
                SELECT * FROM naite_bundle
                 WHERE name = ? AND current_setting('transaction_isolation') <> 'serializable'
                   FOR UPDATE
            )
            SELECT bundle.*, current_setting('transaction_isolation') = 'serializable' AS refused
              FROM (VALUES (1)) AS one LEFT JOIN bundle ON true""";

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

    /**
     * One statement, so that a caller's transaction never keeps a bundle without its documents. It does nothing if the
     * isolation level is refused, because the commit may already be on its way.
     */
    private static final String CREATE_BUNDLE = """
            WITH bundle AS (
                INSERT INTO naite_bundle (head_version, head_created_at, head_hash, head_author, head_message,
                                          next_doc_id, undo_count, undo_bytes, name)
                SELECT ?, ?, ?, ?, ?, ?, ?, ?, ?
                 WHERE current_setting('transaction_isolation') <> 'serializable'
                ON CONFLICT (name) DO NOTHING
                RETURNING id
            ), added AS (
                INSERT INTO naite_head (bundle_id, doc_id, doc_key, content_hash, content_size, content)
                SELECT bundle.id, doc.*
                  FROM bundle, unnest(?::int[], ?::text[], ?::bytea[], ?::int[], ?::bytea[]) AS doc
            )
            SELECT (SELECT id FROM bundle) AS created,
                   current_setting('transaction_isolation') = 'serializable' AS refused""";

    private static final String CURRENT_VERSION = "SELECT head_version FROM naite_bundle WHERE name = ?";

    /**
     * Everything one new version changes, except for the first version. It does nothing unless the latest version is the
     * one that the change was made for, or if the isolation level is refused. Everything else waits for the row of the
     * bundle, so that a writer without the lock is as safe as one that holds it. If a document to replace is not there,
     * the version is null, which the table refuses: otherwise the new text would be lost.
     */
    private static final String REPLACE_HEAD = """
            WITH bundle AS (
                UPDATE naite_bundle
                   SET head_version = ?, head_created_at = ?, head_hash = ?, head_author = ?, head_message = ?,
                       next_doc_id = ?, undo_count = ?, undo_bytes = ?
                 WHERE id = ? AND head_version = ? AND head_created_at = ? AND head_hash = ?
                   AND next_doc_id = ? AND undo_count = ? AND undo_bytes = ?
                   AND current_setting('transaction_isolation') <> 'serializable'
                RETURNING id, set_config('naite.saved', ?, true)
            )""";

    private static final String REMOVED = """
            , removed AS (
                DELETE FROM naite_head WHERE bundle_id = (SELECT id FROM bundle) AND doc_id = ANY (?)
                RETURNING doc_id
            )""";

    private static final String CHANGED = """
            , changed AS (
                UPDATE naite_head
                   SET content_hash = doc.hash, content_size = doc.size, content = doc.content
                  FROM unnest(?::int[], ?::text[], ?::bytea[], ?::int[], ?::bytea[])
                       AS doc (id, key, hash, size, content)
                 WHERE bundle_id = (SELECT id FROM bundle) AND doc_id = doc.id AND doc_key = doc.key
                RETURNING doc_id
            )""";

    private static final String ADDED = """
            , added AS (
                INSERT INTO naite_head (bundle_id, doc_id, doc_key, content_hash, content_size, content)
                SELECT bundle.id, doc.*
                  FROM bundle, unnest(?::int[], ?::text[], ?::bytea[], ?::int[], ?::bytea[]) AS doc
            )""";

    private static final String SUPERSEDED = """

            INSERT INTO naite_history (bundle_id, version, created_at, state_hash, author, message, keyframe, payload)
            SELECT id, CASE WHEN %s = ? THEN ?::bigint END, ?, ?, ?, ?, ?, ? FROM bundle""";

    private static final String COUNT_REMOVED = "(SELECT count(*) FROM removed)";
    private static final String COUNT_CHANGED = "(SELECT count(*) FROM changed)";

    /** Leaves out what the version does not need, because the database would spend time on it all the same. */
    private static String replaceHead(HeadUpdate update) {
        StringBuilder sql = new StringBuilder(REPLACE_HEAD);
        List<String> replaced = new ArrayList<>();
        if (!update.removals().isEmpty()) {
            sql.append(REMOVED);
            replaced.add(COUNT_REMOVED);
        }
        if (!update.changed().isEmpty()) {
            sql.append(CHANGED);
            replaced.add(COUNT_CHANGED);
        }
        if (!update.added().isEmpty()) {
            sql.append(ADDED);
        }
        sql.append(SUPERSEDED.formatted(replaced.isEmpty() ? "0" : String.join(" + ", replaced)));
        update.cutoff().ifPresent(cutoff -> sql.append(';').append(PRUNE_SAVED));
        return sql.toString();
    }

    /**
     * Versions and times grow together, so everything to delete is older than the first version to keep. By age, that is
     * the version before the first one saved in time, because it was the latest until then.
     *
     * <p>It must follow the statement that locks or changes the bundle: joined with the lock, it could miss the versions
     * that were saved during the wait. It does nothing if the isolation level is refused.
     */
    private static final String PRUNE = """
            WITH bundle AS (
                SELECT id, head_version AS version, head_created_at AS created_at
                  FROM naite_bundle
                 WHERE name = ? AND current_setting('transaction_isolation') <> 'serializable'%s
            )
            DELETE FROM naite_history
             WHERE bundle_id = (SELECT id FROM bundle)
               AND version < GREATEST(
                       (SELECT version FROM bundle) - ? + 1,
                       LEAST(
                           (SELECT version FROM bundle) - ? + 1,
                           COALESCE((SELECT version - 1 FROM naite_history
                                      WHERE bundle_id = (SELECT id FROM bundle) AND created_at >= ?
                                      ORDER BY version LIMIT 1),
                                    (SELECT CASE WHEN created_at >= ? THEN version - 1 ELSE version END
                                       FROM bundle))))""";

    private static final String PRUNE_ANY = PRUNE.formatted("");

    /**
     * Does nothing unless this transaction saved the bundle. The latest version cannot tell, because someone else may have
     * saved the same text at the same time. The setting can, because each save sets it to a value of its own.
     */
    private static final String PRUNE_SAVED = PRUNE.formatted(" AND current_setting('naite.saved', true) = ?");

    private static final String COMMIT = ";COMMIT";

    private final Connection connection;
    private final String bundle;
    private Long id;
    private Head head = Head.NEW;
    private final List<HeadDoc> docs = new ArrayList<>();
    /** The content that was read so far, by document id. */
    private final Map<Integer, byte[]> known = new HashMap<>();

    private PostgresSession(Connection connection, String bundle) {
        this.connection = connection;
        this.bundle = bundle;
    }

    /** Starts a bundle. It is inserted by {@link #apply}, which fails if someone else was faster. */
    static PostgresSession create(Connection connection, String bundle) {
        return new PostgresSession(connection, bundle);
    }

    /**
     * Waits for other writers, then prunes. Returns 0 if the bundle does not exist.
     *
     * @param commits whether the last statement ends the transaction
     */
    static int prune(Connection connection, String bundle, Cutoff cutoff, boolean commits) throws SQLException {
        String sql = LOCK + ";" + PRUNE_ANY + (commits ? COMMIT : "");
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            Parameters parameters = new Parameters(statement);
            parameters.add(bundle);
            parameters.add(bundle);
            addCutoff(parameters, cutoff);
            statement.execute();
            try (ResultSet result = statement.getResultSet()) {
                result.next();
                refuseSerializable(result);
            }
            statement.getMoreResults();
            return statement.getUpdateCount();
        }
    }

    /** Waits for other writers and returns nothing if the bundle does not exist. */
    static Optional<PostgresSession> lock(Connection connection, String bundle, ContentHint hint) throws SQLException {
        PostgresSession session = new PostgresSession(connection, bundle);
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
        result.next();
        refuseSerializable(result);
        id = result.getObject("id", Long.class);
        if (id == null) {
            return false;
        }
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
                known.put(doc.id(), content);
            }
        }
    }

    private static void refuseSerializable(ResultSet result) throws SQLException {
        if (result.getBoolean("refused")) {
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
        List<Integer> missing =
                docIds.stream().filter(docId -> !known.containsKey(docId)).toList();
        if (missing.isEmpty()) {
            return known;
        }
        try (PreparedStatement statement = connection.prepareStatement(CONTENTS)) {
            Parameters parameters = new Parameters(statement);
            parameters.add(id);
            parameters.addIntegers(missing.stream());
            try (ResultSet result = statement.executeQuery()) {
                while (result.next()) {
                    known.put(result.getInt("doc_id"), result.getBytes("content"));
                }
            }
            return known;
        } catch (SQLException e) {
            throw new StorageException(bundle, "cannot read the latest documents", e);
        }
    }

    /**
     * Writes the new version, then prunes.
     *
     * @param commits whether the last statement ends the transaction
     */
    void apply(HeadUpdate update, boolean commits) throws SQLException {
        if (id == null) {
            createBundle(update, commits); // Its only version is the latest, so there is nothing to prune.
        } else if (!replaceHead(connection, bundle, id, head, update, commits)) {
            throw new SQLException("the locked bundle changed");
        }
    }

    /** What is known of the version that was the latest before {@link #apply}. */
    KnownHead before() {
        return new KnownHead(id, head, docs, known);
    }

    private void createBundle(HeadUpdate update, boolean commits) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(CREATE_BUNDLE + (commits ? COMMIT : ""))) {
            Parameters parameters = new Parameters(statement);
            addHead(parameters, update.head());
            parameters.add(bundle);
            addDocuments(parameters, update.added());
            statement.execute();
            try (ResultSet result = statement.getResultSet()) {
                result.next();
                refuseSerializable(result);
                id = result.getObject("created", Long.class);
                if (id != null) {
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

    /**
     * Sends the new version, the pruning and the commit together. If one of them fails, none takes effect.
     *
     * @param before the version that {@code update} was made for
     * @param commits whether the last statement ends the transaction
     * @return whether that was still the latest version; if not, nothing changed
     */
    static boolean replaceHead(
            Connection connection, String bundle, long id, Head before, HeadUpdate update, boolean commits)
            throws SQLException {
        String sql = replaceHead(update) + (commits ? COMMIT : "");
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            Parameters parameters = new Parameters(statement);
            addHead(parameters, update.head());
            parameters.add(id);
            addIdentity(parameters, before);
            parameters.add(before.nextDocId());
            parameters.add(before.undoCount());
            parameters.add(before.undoBytes());
            String save = UUID.randomUUID().toString();
            parameters.add(save);

            if (!update.removals().isEmpty()) {
                parameters.addIntegers(update.removals().stream());
            }
            if (!update.changed().isEmpty()) {
                addDocuments(parameters, update.changed());
            }
            if (!update.added().isEmpty()) {
                addDocuments(parameters, update.added());
            }

            HistoryRow row = update.superseded().orElseThrow();
            parameters.add((long) update.removals().size() + update.changed().size());
            parameters.add(row.version());
            parameters.add(row.createdAt());
            parameters.add(row.stateHash());
            addCommit(parameters, row.commit());
            parameters.add(row.keyframe());
            parameters.add(row.payload());

            if (update.cutoff().isPresent()) {
                parameters.add(bundle);
                parameters.add(save);
                addCutoff(parameters, update.cutoff().get());
            }
            statement.execute();
            return statement.getUpdateCount() == 1;
        }
    }

    /** Which version it is, even if the bundle was deleted and created again. */
    static void addIdentity(Parameters parameters, Head head) throws SQLException {
        parameters.add(head.version());
        parameters.add(head.createdAt());
        parameters.add(head.stateHash());
    }

    private static void addDocuments(Parameters parameters, List<HeadContent> docs) throws SQLException {
        parameters.addIntegers(docs.stream().map(content -> content.doc().id()));
        parameters.addTexts(docs.stream().map(content -> content.doc().key()).toList());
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

    private static void addCutoff(Parameters parameters, Cutoff cutoff) throws SQLException {
        parameters.add(cutoff.maxVersions());
        parameters.add(cutoff.minVersions());
        parameters.addBound(cutoff.since());
        parameters.addBound(cutoff.since());
    }
}
