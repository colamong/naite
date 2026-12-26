package io.github.colamong.naite.jdbc;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import io.github.colamong.naite.Changes;
import io.github.colamong.naite.Naite;
import io.github.colamong.naite.Retention;
import io.github.colamong.naite.StorageException;
import io.github.colamong.naite.TestDatabase;
import io.github.colamong.naite.VersionConflictException;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.postgresql.PGConnection;
import org.postgresql.jdbc.AutoSave;

class PostgresTransactionTest {

    @RegisterExtension
    static final TestDatabase DATABASE = new TestDatabase();

    private final String bundle = "bundle-" + UUID.randomUUID();
    private final Naite naite = Naite.jdbc(DATABASE.dataSource()).build();

    @BeforeAll
    static void createTables() {
        Naite.createSchema(DATABASE.dataSource());
    }

    @Test
    void followsTheTransactionOfTheCaller() throws SQLException {
        naite.save(bundle, 0, Map.of("a", "1"));
        try (Connection connection = transaction(Connection.TRANSACTION_READ_COMMITTED)) {
            naite.on(connection).save(bundle, 1, Map.of("a", "2"));
            assertThat(naite.on(connection).latest(bundle).orElseThrow().version()).isEqualTo(2);
            assertThat(naite.latest(bundle).orElseThrow().version()).isEqualTo(1);
            connection.rollback();
            assertThat(naite.latest(bundle).orElseThrow().version()).isEqualTo(1);

            naite.on(connection).save(bundle, 1, Map.of("a", "3"));
            naite.on(connection).prune(bundle, Retention.keepLast(1));
            connection.commit();
        }
        assertThat(naite.latest(bundle).orElseThrow().documents()).isEqualTo(Map.of("a", "3"));
        assertThat(naite.versions(bundle)).hasSize(1);
    }

    @Test
    void aConflictDoesNotBreakTheTransactionOfTheCaller() throws SQLException {
        naite.save(bundle, 0, Map.of("a", "1"));
        naite.save(bundle, 1, Map.of("a", "2"));
        try (Connection connection = transaction(Connection.TRANSACTION_READ_COMMITTED)) {
            for (long expected : new long[] {0, 1, 7}) {
                assertThatExceptionOfType(VersionConflictException.class)
                        .isThrownBy(() -> naite.on(connection).save(bundle, expected, Map.of()))
                        .satisfies(e -> assertThat(e.actualVersion()).hasValue(2));
            }
            assertThat(naite.on(connection).save(bundle, 2, Map.of("a", "3"))).isEqualTo(3);
            connection.commit();
        }
        assertThat(naite.latest(bundle).orElseThrow().version()).isEqualTo(3);
    }

    @Test
    void refusesConnectionsThatCannotKeepAVersionWhole() throws SQLException {
        naite.save(bundle, 0, Map.of("a", "1"));
        try (Connection connection = DATABASE.dataSource().getConnection()) {
            assertRefusesToWrite(naite.on(connection));
            assertThat(naite.on(connection).read(bundle, 1).version()).isEqualTo(1);
        }
        try (Connection connection = transaction(Connection.TRANSACTION_SERIALIZABLE)) {
            assertRefusesToWrite(naite.on(connection));
            connection.rollback();
        }
        assertThatIllegalArgumentException().isThrownBy(() -> naite.on(null));
        assertThat(naite.versions(bundle)).hasSize(1);
    }

    private void assertRefusesToWrite(Naite naite) {
        assertThatIllegalStateException().isThrownBy(() -> naite.save(bundle, 1, Map.of()));
        assertThatIllegalStateException().isThrownBy(() -> naite.save(bundle + "-new", 0, Map.of()));
        assertThatIllegalStateException().isThrownBy(() -> naite.prune(bundle, Retention.keepLast(1)));
    }

    @Test
    void repeatableReadReportsAConflictWithoutTheWinner() throws SQLException {
        naite.save(bundle, 0, Map.of("a", "1"));
        try (Connection connection = transaction(Connection.TRANSACTION_REPEATABLE_READ)) {
            assertThat(naite.on(connection).latest(bundle)).isPresent(); // The snapshot starts here.
            naite.save(bundle, 1, Map.of("a", "winner"));

            assertThatExceptionOfType(VersionConflictException.class)
                    .isThrownBy(() -> naite.on(connection).save(bundle, 1, Map.of("a", "loser")))
                    .satisfies(e -> assertThat(e.actualVersion()).isEmpty());
            connection.rollback();
        }
        String fresh = bundle + "-new";
        try (Connection connection = transaction(Connection.TRANSACTION_REPEATABLE_READ)) {
            assertThat(naite.on(connection).latest(fresh)).isEmpty();
            naite.save(fresh, 0, Map.of("a", "winner"));

            assertThatExceptionOfType(VersionConflictException.class)
                    .isThrownBy(() -> naite.on(connection).save(fresh, 0, Map.of("a", "loser")))
                    .satisfies(e -> assertThat(e.actualVersion()).isEmpty());
            connection.rollback();
        }
        assertThat(naite.latest(bundle).orElseThrow().documents()).isEqualTo(Map.of("a", "winner"));
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void returnsConnectionsAsTheyWere(boolean autoCommit) throws SQLException {
        try (Connection connection = DATABASE.dataSource().getConnection()) {
            int backend = connection.unwrap(PGConnection.class).getBackendPID();
            connection.setAutoCommit(autoCommit);
            Naite naite = Naite.jdbc(poolThatResetsNothing(connection)).build();
            List<Callable<?>> calls = List.of(
                    () -> naite.save(bundle, 0, Map.of("a", "1")),
                    () -> naite.save(bundle, 0, Map.of("a", "1")),
                    () -> naite.save(bundle, 1, Changes.builder().remove("x").build()),
                    () -> naite.latest(bundle),
                    () -> naite.read(bundle, 9),
                    () -> naite.versions(bundle),
                    () -> naite.prune(bundle, Retention.keepLast(1)));
            for (Callable<?> call : calls) {
                try {
                    call.call();
                } catch (Exception expected) {
                    assertThat(expected).isNotInstanceOf(StorageException.class);
                }
                assertThat(stateOf(backend)).isEqualTo("idle"); // Not "idle in transaction".
                assertThat(connection.getAutoCommit()).isEqualTo(autoCommit);
            }
        }
        assertThat(naite.versions(bundle)).hasSize(1);
    }

    /** Round trips decide how many versions per second a server can save. */
    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void savesInTwoRoundTrips(boolean retention) throws SQLException {
        naite.save(bundle, 0, Map.of("a", "1", "b", "1", "c", "1"));
        List<String> calls = new ArrayList<>();
        try (Connection connection = DATABASE.dataSource().getConnection()) {
            int backend = connection.unwrap(PGConnection.class).getBackendPID();
            Connection watched = proxy(Connection.class, (method, args) -> {
                if (method.getName().equals("prepareStatement")) {
                    calls.add("statement");
                }
                if (method.getName().equals("commit")) {
                    calls.add("commit while " + currentStateOf(backend));
                }
                return method.getName().equals("close") ? null : method.invoke(connection, args);
            });
            Naite.Builder builder = Naite.jdbc(proxy(DataSource.class, (method, args) -> watched));
            if (retention) {
                builder.retention(Retention.keepLast(2));
            }
            builder.build().save(bundle, 1, Map.of("a", "1", "b", "2", "d", "1"));
        }
        // Nothing is left to do for the last call, so it does not reach the database.
        assertThat(calls).containsExactly("statement", "statement", "commit while idle");
        assertThat(naite.read(bundle, 1).documents()).isEqualTo(Map.of("a", "1", "b", "1", "c", "1"));
        assertThat(naite.read(bundle, 2).documents()).isEqualTo(Map.of("a", "1", "b", "2", "d", "1"));
    }

    /** With autosave, only the statement that failed is undone. */
    @Test
    void createsABundleWholeOrNotAtAll() throws SQLException {
        DATABASE.execute("ALTER TABLE naite_head ADD CONSTRAINT refused CHECK (doc_key <> 'refused')");
        try (Connection connection = transaction(Connection.TRANSACTION_READ_COMMITTED)) {
            PGConnection postgres = connection.unwrap(PGConnection.class);
            AutoSave before = postgres.getAutosave();
            postgres.setAutosave(AutoSave.ALWAYS);
            try {
                assertThatExceptionOfType(StorageException.class)
                        .isThrownBy(() -> naite.on(connection).save(bundle, 0, Map.of("refused", "1")));
                connection.commit();
            } finally {
                postgres.setAutosave(before);
            }
        } finally {
            DATABASE.execute("ALTER TABLE naite_head DROP CONSTRAINT refused");
        }
        assertThat(naite.versions(bundle)).isEmpty();
        assertThat(naite.save(bundle, 0, Map.of("a", "1"))).isEqualTo(1);
    }

    @Test
    void savesNothingWhenTheLastStatementFails() throws SQLException {
        naite.save(bundle, 0, Map.of("a", "1"));
        TestDatabase guarded = new TestDatabase();
        guarded.beforeAll(null);
        try {
            Naite.createSchema(guarded.dataSource());
            guarded.execute("ALTER TABLE naite_history ADD CHECK (version < 2)");
            Naite naite = Naite.jdbc(guarded.dataSource()).build();
            naite.save(bundle, 0, Map.of("a", "1"));
            naite.save(bundle, 1, Map.of("a", "2"));

            assertThatExceptionOfType(StorageException.class)
                    .isThrownBy(() -> naite.save(bundle, 2, Map.of("a", "3", "b", "3")));
            assertThat(naite.latest(bundle).orElseThrow().version()).isEqualTo(2);
            assertThat(naite.latest(bundle).orElseThrow().documents()).isEqualTo(Map.of("a", "2"));
            assertThat(naite.read(bundle, 1).documents()).isEqualTo(Map.of("a", "1"));
        } finally {
            guarded.afterAll(null);
        }
    }

    @ParameterizedTest
    @CsvSource({
        "preferQueryMode, simple",
        "preferQueryMode, extendedForPrepared",
        "prepareThreshold, 1",
        "prepareThreshold, 0",
        "autosave, always",
        "binaryTransfer, false"
    })
    void worksWithOtherDriverSettings(String property, String value) {
        HikariConfig config = new HikariConfig();
        DATABASE.dataSource().copyStateTo(config);
        config.setPoolName(null);
        config.setMaximumPoolSize(1);
        config.addDataSourceProperty(property, value);
        config.addDataSourceProperty("cleanupSavepoints", "true");
        try (HikariDataSource pool = new HikariDataSource(config)) {
            Naite naite = Naite.jdbc(pool).retention(Retention.keepLast(5)).build();
            for (int version = 0; version < 8; version++) {
                naite.save(bundle, version, Map.of("a", "글 " + version, "key-" + version, "\\ ' \" {,}"));
            }
            assertThatExceptionOfType(VersionConflictException.class)
                    .isThrownBy(() -> naite.save(bundle, 3, Map.of()));
            assertThat(naite.versions(bundle)).hasSize(5);
            for (int version = 4; version <= 8; version++) {
                assertThat(naite.read(bundle, version).documents())
                        .isEqualTo(Map.of("a", "글 " + (version - 1), "key-" + (version - 1), "\\ ' \" {,}"));
            }
        }
    }

    /** Always hands out the same connection and ignores that it was closed. */
    private static DataSource poolThatResetsNothing(Connection connection) {
        Connection unclosed = proxy(Connection.class, (method, args) ->
                method.getName().equals("close") ? null : method.invoke(connection, args));
        return proxy(DataSource.class, (method, args) -> unclosed);
    }

    private interface Call {
        Object invoke(Method method, Object[] args) throws ReflectiveOperationException;
    }

    private static <T> T proxy(Class<T> type, Call call) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] {type}, (self, method, args) -> {
            try {
                return call.invoke(method, args);
            } catch (InvocationTargetException e) {
                throw e.getCause();
            }
        }));
    }

    private static String currentStateOf(int backend) {
        try {
            return stateOf(backend);
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String stateOf(int backend) throws SQLException {
        try (Connection connection = DATABASE.dataSource().getConnection();
                Statement statement = connection.createStatement();
                ResultSet result =
                        statement.executeQuery("SELECT state FROM pg_stat_activity WHERE pid = " + backend)) {
            result.next();
            return result.getString(1);
        }
    }

    @Test
    void wrapsDatabaseErrors() {
        HikariConfig config = new HikariConfig();
        DATABASE.dataSource().copyStateTo(config);
        config.setPoolName(null);
        config.setSchema("pg_catalog");
        try (HikariDataSource elsewhere = new HikariDataSource(config)) {
            Naite naite = Naite.jdbc(elsewhere).build();
            assertThatExceptionOfType(StorageException.class)
                    .isThrownBy(() -> naite.latest(bundle))
                    .withCauseInstanceOf(SQLException.class);
            assertThatExceptionOfType(StorageException.class)
                    .isThrownBy(() -> naite.save(bundle, 0, Map.of()))
                    .withCauseInstanceOf(SQLException.class);
        }
    }

    @Test
    void createsTablesOnceEvenWhenServersStartTogether() throws Exception {
        TestDatabase empty = new TestDatabase();
        empty.beforeAll(null);
        try (ExecutorService servers = Executors.newFixedThreadPool(8)) {
            List<Callable<Object>> starts = Collections.nCopies(
                    8, Executors.callable(() -> Naite.createSchema(empty.dataSource())));
            for (Future<Object> start : servers.invokeAll(starts)) {
                start.get();
            }
            Naite naite = Naite.jdbc(empty.dataSource()).build();
            naite.save(bundle, 0, Map.of("a", "1"));
            Naite.createSchema(empty.dataSource());
            assertThat(naite.latest(bundle)).isPresent();
        } finally {
            empty.afterAll(null);
        }
    }

    private static Connection transaction(int isolation) throws SQLException {
        Connection connection = DATABASE.dataSource().getConnection();
        connection.setAutoCommit(false);
        connection.setTransactionIsolation(isolation);
        return connection;
    }
}
