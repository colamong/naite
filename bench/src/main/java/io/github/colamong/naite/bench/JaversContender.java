package io.github.colamong.naite.bench;

import java.math.BigDecimal;
import java.sql.Array;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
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
 * keeps a small table with the versions, the JaVers commit each one ends at, and the keys it has.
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
                    PRIMARY KEY (bundle, version)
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
            BigDecimal lastCommit = expected == 0 ? BigDecimal.ZERO : version(bundle, expected).lastCommit().valueAsNumber();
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
            // The primary key settles races.
            try (PreparedStatement statement = connection.prepareStatement(
                    "INSERT INTO bundle_version (bundle, version, last_commit, keys) VALUES (?, ?, ?, ?)")) {
                statement.setString(1, bundle);
                statement.setLong(2, expected + 1);
                statement.setBigDecimal(3, lastCommit);
                statement.setArray(4, connection.createArrayOf("text", state.keySet().toArray()));
                statement.executeUpdate();
            }
            return expected + 1;
        });
    }

    private Version version(String bundle, long version) throws SQLException {
        String latest = "SELECT last_commit, keys FROM bundle_version WHERE bundle = ? ORDER BY version DESC LIMIT 1";
        String exact = "SELECT last_commit, keys FROM bundle_version WHERE bundle = ? AND version = ?";
        boolean any = version == Long.MAX_VALUE;
        try (PreparedStatement statement = current.get().prepareStatement(any ? latest : exact)) {
            statement.setString(1, bundle);
            if (!any) {
                statement.setLong(2, version);
            }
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
        return inTransaction(connection -> state(bundle, version(bundle, Long.MAX_VALUE), true));
    }

    @Override
    public Map<String, String> read(String bundle, long version) {
        return inTransaction(connection -> state(bundle, version(bundle, version), false));
    }

    private Map<String, String> state(String bundle, Version version, boolean latest) {
        Map<String, String> state = new HashMap<>();
        if (lookup == Lookup.BY_DOCUMENT) {
            for (String key : version.keys()) {
                state.put(key, text(id(bundle, key), version, latest));
            }
            return state;
        }
        Set<String> wanted = new HashSet<>(version.keys());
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

    private String text(String id, Version version, boolean latest) {
        Optional<CdoSnapshot> snapshot = latest
                ? javers.getLatestSnapshot(id, Doc.class)
                : javers
                        .findSnapshots(QueryBuilder.byInstanceId(id, Doc.class)
                                .toCommitId(version.lastCommit())
                                .limit(1)
                                .build())
                        .stream()
                        .findFirst();
        return (String) snapshot.orElseThrow().getPropertyValue("text");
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

    @Override
    public int diff(String bundle, long before, long after) {
        return Corpus.changedKeys(read(bundle, before), read(bundle, after)).size();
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

    /** Without the table that this class had to add. */
    @Override
    public long historyBytes() {
        return database.sizeBytes("bundle_version");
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
