package io.github.colamong.naite.bench;

import java.math.BigDecimal;
import java.sql.Array;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.javers.core.Javers;
import org.javers.core.JaversBuilder;
import org.javers.core.commit.CommitId;
import org.javers.core.metamodel.annotation.Id;
import org.javers.core.metamodel.annotation.TypeName;
import org.javers.core.metamodel.object.CdoSnapshot;
import org.javers.repository.jql.QueryBuilder;
import org.javers.repository.sql.DialectName;
import org.javers.repository.sql.SqlRepositoryBuilder;

/**
 * JaVers with one entity per document, committing only the documents that changed.
 *
 * <p>JaVers has no version of a group of objects, and it records nothing when no object changed. So the application
 * keeps a small table with the versions, the JaVers commit each one ends at, the keys it has and the keys it changed.
 * As with Envers, the application also has its live table, which is the fastest place to read the latest version.
 */
final class JaversContender implements Contender {

    /** How a version is collected. Which one is faster depends on the bundle, so both are measured. */
    enum Lookup {
        /** One query for each document. */
        BY_DOCUMENT("javers-by-document"),
        /** One query for all snapshots of the bundle, of which the newest ones count. */
        BY_COMMIT_PROPERTY("javers-by-property");

        private final String label;

        Lookup(String label) {
            this.label = label;
        }
    }

    @TypeName("doc")
    static final class Doc {

        @Id
        private final String id;

        private final String text;

        Doc(String id, String text) {
            this.id = id;
            this.text = text;
        }
    }

    private record Version(CommitId lastCommit, List<String> keys) {}

    private static final String AUTHOR = "author";
    private static final String BUNDLE = "bundle";

    private final Database database;
    private final Lookup lookup;
    private final ThreadLocal<Connection> current = new ThreadLocal<>();
    private Javers javers;

    JaversContender(Database database, Lookup lookup) {
        this.database = database;
        this.lookup = lookup;
    }

    @Override
    public String name() {
        return lookup.label;
    }

    @Override
    public void reset() {
        database.reset();
        database.execute("""
                CREATE TABLE bundle_version (
                    bundle      TEXT          NOT NULL,
                    version     BIGINT        NOT NULL,
                    created_at  TIMESTAMPTZ   NOT NULL DEFAULT now(),
                    author      TEXT,
                    message     TEXT,
                    last_commit NUMERIC(22,2) NOT NULL,
                    keys        TEXT[]        NOT NULL,
                    changed     TEXT[]        NOT NULL,
                    PRIMARY KEY (bundle, version)
                )""");
        database.execute("""
                CREATE TABLE doc (
                    bundle  TEXT NOT NULL,
                    doc_key TEXT NOT NULL,
                    text    TEXT NOT NULL,
                    PRIMARY KEY (bundle, doc_key)
                )""");
        // The repository creates its tables and the indexes its documentation asks for.
        javers = inTransaction(connection -> JaversBuilder.javers()
                .registerJaversRepository(SqlRepositoryBuilder.sqlRepository()
                        .withConnectionProvider(current::get)
                        .withDialect(DialectName.POSTGRES)
                        .withSchema(database.schema())
                        .build())
                .build());
    }

    private static String id(String bundle, String key) {
        return bundle + "/" + key;
    }

    @Override
    public long save(String bundle, long expected, Map<String, String> state, Set<String> changedKeys) {
        return inTransaction(connection -> {
            BigDecimal lastCommit = expected == 0 ? BigDecimal.ZERO : lastCommit(bundle, expected);
            Map<String, String> properties = Map.of(BUNDLE, bundle);
            for (String key : changedKeys) {
                String text = state.get(key);
                Doc doc = new Doc(id(bundle, key), text);
                CommitId commit = (text == null
                                ? javers.commitShallowDelete(AUTHOR, doc, properties)
                                : javers.commit(AUTHOR, doc, properties))
                        .getId();
                lastCommit = commit.valueAsNumber();
            }
            saveLive(connection, bundle, state, changedKeys);
            // The primary key settles races.
            try (PreparedStatement statement = connection.prepareStatement(
                    "INSERT INTO bundle_version (bundle, version, last_commit, keys, changed) VALUES (?, ?, ?, ?, ?)")) {
                statement.setString(1, bundle);
                statement.setLong(2, expected + 1);
                statement.setBigDecimal(3, lastCommit);
                statement.setArray(4, connection.createArrayOf("text", state.keySet().toArray()));
                statement.setArray(5, connection.createArrayOf("text", changedKeys.toArray()));
                statement.executeUpdate();
            }
            return expected + 1;
        });
    }

    private static void saveLive(
            Connection connection, String bundle, Map<String, String> state, Set<String> changedKeys)
            throws SQLException {
        try (PreparedStatement put = connection.prepareStatement("""
                        INSERT INTO doc (bundle, doc_key, text) VALUES (?, ?, ?)
                        ON CONFLICT (bundle, doc_key) DO UPDATE SET text = excluded.text""");
                PreparedStatement remove =
                        connection.prepareStatement("DELETE FROM doc WHERE bundle = ? AND doc_key = ?")) {
            for (String key : changedKeys) {
                PreparedStatement statement = state.containsKey(key) ? put : remove;
                statement.setString(1, bundle);
                statement.setString(2, key);
                if (statement == put) {
                    put.setString(3, state.get(key));
                }
                statement.addBatch();
            }
            put.executeBatch();
            remove.executeBatch();
        }
    }

    private BigDecimal lastCommit(String bundle, long version) throws SQLException {
        try (PreparedStatement statement = current.get()
                .prepareStatement("SELECT last_commit FROM bundle_version WHERE bundle = ? AND version = ?")) {
            statement.setString(1, bundle);
            statement.setLong(2, version);
            try (ResultSet result = statement.executeQuery()) {
                if (!result.next()) {
                    throw new IllegalStateException("no such version");
                }
                return result.getBigDecimal(1);
            }
        }
    }

    private Version version(String bundle, long version) throws SQLException {
        try (PreparedStatement statement = current.get()
                .prepareStatement("SELECT last_commit, keys FROM bundle_version WHERE bundle = ? AND version = ?")) {
            statement.setString(1, bundle);
            statement.setLong(2, version);
            try (ResultSet result = statement.executeQuery()) {
                if (!result.next()) {
                    throw new IllegalStateException("no such version");
                }
                Array keys = result.getArray(2);
                return new Version(CommitId.valueOf(result.getBigDecimal(1)), Arrays.asList((String[]) keys.getArray()));
            }
        }
    }

    @Override
    public Map<String, String> latest(String bundle) {
        return database.run(connection -> {
            try (PreparedStatement statement =
                    connection.prepareStatement("SELECT doc_key, text FROM doc WHERE bundle = ?")) {
                statement.setString(1, bundle);
                Map<String, String> texts = new HashMap<>();
                try (ResultSet result = statement.executeQuery()) {
                    while (result.next()) {
                        texts.put(result.getString(1), result.getString(2));
                    }
                }
                return texts;
            }
        });
    }

    @Override
    public Map<String, String> read(String bundle, long version) {
        return inTransaction(connection -> {
            Version wanted = version(bundle, version);
            return state(bundle, wanted, wanted.keys());
        });
    }

    private Map<String, String> state(String bundle, Version version, Collection<String> keys) {
        Map<String, String> state = new HashMap<>();
        if (lookup == Lookup.BY_DOCUMENT) {
            for (String key : keys) {
                state.put(key, text(id(bundle, key), version));
            }
            return state;
        }
        Set<String> wanted = new HashSet<>(keys);
        QueryBuilder query = QueryBuilder.byClass(Doc.class)
                .withCommitProperty(BUNDLE, bundle)
                .toCommitId(version.lastCommit())
                .limit(Integer.MAX_VALUE);
        for (CdoSnapshot snapshot : javers.findSnapshots(query.build())) { // Newest first.
            String id = snapshot.getGlobalId().value().substring("doc/".length());
            String key = id.substring(bundle.length() + 1);
            if (wanted.remove(key)) {
                state.put(key, (String) snapshot.getPropertyValue("text"));
            }
        }
        return state;
    }

    private String text(String id, Version version) {
        return (String) javers
                .findSnapshots(QueryBuilder.byInstanceId(id, Doc.class)
                        .toCommitId(version.lastCommit())
                        .limit(1)
                        .build())
                .getFirst()
                .getPropertyValue("text");
    }

    @Override
    public int list(String bundle) {
        return database.run(connection -> {
            try (PreparedStatement statement = connection.prepareStatement("""
                    SELECT version, created_at, author, message FROM bundle_version
                     WHERE bundle = ? ORDER BY version DESC""")) {
                statement.setString(1, bundle);
                int versions = 0;
                try (ResultSet result = statement.executeQuery()) {
                    while (result.next()) {
                        result.getLong(1);
                        result.getTimestamp(2);
                        result.getString(3);
                        result.getString(4);
                        versions++;
                    }
                }
                return versions;
            }
        });
    }

    /** Reads only the documents that changed in between. */
    @Override
    public int diff(String bundle, long before, long after) {
        return inTransaction(connection -> {
            Set<String> changed = changedBetween(connection, bundle, before, after);
            return Corpus.changedKeys(
                            texts(bundle, version(bundle, before), changed),
                            texts(bundle, version(bundle, after), changed))
                    .size();
        });
    }

    private Map<String, String> texts(String bundle, Version version, Set<String> changed) {
        Set<String> keys = new HashSet<>(changed);
        keys.retainAll(version.keys());
        return keys.isEmpty() ? Map.of() : state(bundle, version, keys);
    }

    private static Set<String> changedBetween(Connection connection, String bundle, long before, long after)
            throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("""
                SELECT DISTINCT unnest(changed) FROM bundle_version
                 WHERE bundle = ? AND version > ? AND version <= ?""")) {
            statement.setString(1, bundle);
            statement.setLong(2, before);
            statement.setLong(3, after);
            Set<String> keys = new HashSet<>();
            try (ResultSet result = statement.executeQuery()) {
                while (result.next()) {
                    keys.add(result.getString(1));
                }
            }
            return keys;
        }
    }

    /** See https://github.com/javers/javers/discussions/1357. */
    @Override
    public boolean canPrune() {
        return false;
    }

    @Override
    public void vacuumIfDue() {
        database.vacuumIfDue();
    }

    @Override
    public long sizeBytes() {
        return database.sizeBytes();
    }

    /** Without the tables of the application. */
    @Override
    public long historyBytes() {
        return database.sizeBytes("bundle_version", "doc");
    }

    @Override
    public void close() {
        database.close();
    }

    private <R> R inTransaction(Database.Work<R> work) {
        return database.run(connection -> {
            connection.setAutoCommit(false);
            current.set(connection);
            try {
                R result = work.apply(connection);
                connection.commit();
                return result;
            } catch (SQLException | RuntimeException e) {
                connection.rollback();
                throw e;
            } finally {
                current.remove();
                connection.setAutoCommit(true);
            }
        });
    }
}
