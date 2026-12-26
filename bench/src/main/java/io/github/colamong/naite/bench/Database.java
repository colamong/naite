package io.github.colamong.naite.bench;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;

/** A connection pool on a schema of its own, so that contenders do not share tables. */
final class Database implements AutoCloseable {

    /** The tables and their TOAST tables, which autovacuum treats as tables of their own. */
    private static final String DUE = """
            SELECT CASE WHEN c.relkind = 't' THEN 'pg_toast.' || c.relname ELSE quote_ident(c.relname) END
              FROM pg_class c
              JOIN pg_stat_all_tables s ON s.relid = c.oid
             WHERE (c.relnamespace = current_schema()::regnamespace AND c.relkind = 'r'
                    OR c.oid IN (SELECT reltoastrelid FROM pg_class
                                  WHERE relnamespace = current_schema()::regnamespace AND relkind = 'r'))
               AND s.n_dead_tup > 50 + 0.2 * s.n_live_tup""";

    private static final String SIZE = """
            SELECT sum(pg_total_relation_size(oid)) FROM pg_class
             WHERE relnamespace = current_schema()::regnamespace AND relkind = 'r' AND relname <> ALL ('{%s}')""";

    private final String schema;
    private final HikariDataSource dataSource;

    Database(String schema, int connections) {
        this.schema = schema;
        HikariConfig config = new HikariConfig();
        config.setJdbcUrl(System.getenv("NAITE_TEST_JDBC_URL"));
        config.setUsername(System.getenv("NAITE_TEST_JDBC_USER"));
        config.setPassword(System.getenv("NAITE_TEST_JDBC_PASSWORD"));
        config.addDataSourceProperty("currentSchema", schema);
        config.setMaximumPoolSize(connections);
        config.setMinimumIdle(connections);
        this.dataSource = new HikariDataSource(config);
    }

    String schema() {
        return schema;
    }

    HikariDataSource dataSource() {
        return dataSource;
    }

    void reset() {
        execute("DROP SCHEMA IF EXISTS " + schema + " CASCADE");
        execute("CREATE SCHEMA " + schema);
    }

    /** So that only {@link #vacuumIfDue} decides when dead rows are removed. */
    void disableAutovacuum() {
        execute("""
                DO $$ DECLARE t regclass; BEGIN
                  FOR t IN SELECT oid FROM pg_class
                            WHERE relnamespace = current_schema()::regnamespace AND relkind = 'r' LOOP
                    EXECUTE format('ALTER TABLE %s SET (autovacuum_enabled = false, toast.autovacuum_enabled = false)', t);
                  END LOOP;
                END $$""");
    }

    void execute(String sql) {
        run(connection -> {
            try (Statement statement = connection.createStatement()) {
                return statement.execute(sql);
            }
        });
    }

    String text(String sql) {
        return run(connection -> {
            try (Statement statement = connection.createStatement();
                    ResultSet result = statement.executeQuery(sql)) {
                result.next();
                return result.getString(1);
            }
        });
    }

    long sizeBytes() {
        return sizeBytes(new String[0]);
    }

    long sizeBytes(String... withoutTables) {
        return Long.parseLong(text(SIZE.formatted(String.join(",", withoutTables))));
    }

    void vacuumIfDue() {
        List<String> due = run(connection -> {
            try (Statement statement = connection.createStatement()) {
                statement.execute("SELECT pg_stat_force_next_flush()");
                List<String> tables = new ArrayList<>();
                try (ResultSet result = statement.executeQuery(DUE)) {
                    while (result.next()) {
                        tables.add(result.getString(1));
                    }
                }
                return tables;
            }
        });
        for (String table : due) {
            execute("VACUUM " + (table.startsWith("pg_toast.") ? "" : "(PROCESS_TOAST false) ") + table);
        }
    }

    interface Work<R> {
        R apply(Connection connection) throws SQLException;
    }

    <R> R run(Work<R> work) {
        try (Connection connection = dataSource.getConnection()) {
            return work.apply(connection);
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
    }

    @Override
    public void close() {
        try {
            execute("DROP SCHEMA IF EXISTS " + schema + " CASCADE");
        } finally {
            dataSource.close();
        }
    }
}
