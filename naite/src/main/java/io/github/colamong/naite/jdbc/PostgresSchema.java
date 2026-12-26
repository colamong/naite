package io.github.colamong.naite.jdbc;

import io.github.colamong.naite.StorageException;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import javax.sql.DataSource;

/** Creates the tables. */
public final class PostgresSchema {

    private static final String SCRIPT = "/io/github/colamong/naite/postgresql/schema.sql";
    /** "naite" in ASCII. Servers that start together would otherwise fail on the same CREATE TABLE. */
    private static final long LOCK = 0x6E61697465L;

    private static final String TABLES_EXIST = """
            SELECT to_regclass('naite_bundle') IS NOT NULL
               AND to_regclass('naite_head') IS NOT NULL
               AND to_regclass('naite_history') IS NOT NULL""";

    private PostgresSchema() {}

    /** Does nothing if the tables exist, so it needs no right to create tables then. */
    public static void create(DataSource dataSource) {
        try {
            Transactions.owned(dataSource).write(connection -> {
                try (Statement statement = connection.createStatement()) {
                    if (!tablesExist(statement)) {
                        statement.execute("SELECT pg_advisory_xact_lock(" + LOCK + ")");
                        statement.execute(script());
                    }
                }
                return null;
            });
        } catch (SQLException e) {
            throw new StorageException("cannot create the naite tables", e);
        }
    }

    private static boolean tablesExist(Statement statement) throws SQLException {
        try (ResultSet result = statement.executeQuery(TABLES_EXIST)) {
            result.next();
            return result.getBoolean(1);
        }
    }

    private static String script() {
        try (InputStream in = PostgresSchema.class.getResourceAsStream(SCRIPT)) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
