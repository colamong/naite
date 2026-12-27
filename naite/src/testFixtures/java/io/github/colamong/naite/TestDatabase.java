package io.github.colamong.naite;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.UUID;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.extension.AfterAllCallback;
import org.junit.jupiter.api.extension.BeforeAllCallback;
import org.junit.jupiter.api.extension.ExtensionContext;

/** A PostgreSQL schema that lives as long as one test class. */
public final class TestDatabase implements BeforeAllCallback, AfterAllCallback {

    private static final String URL_VARIABLE = "NAITE_TEST_JDBC_URL";
    private static final int CONNECTIONS = 40;

    private final String schema = "naite_test_" + UUID.randomUUID().toString().replace("-", "");
    private HikariDataSource dataSource;

    @Override
    public void beforeAll(ExtensionContext context) throws SQLException {
        Assumptions.assumeFalse(Boolean.getBoolean("naite.skipDb"), "-PskipDb");
        String url = System.getenv(URL_VARIABLE);
        if (url == null) {
            throw new IllegalStateException(
                    URL_VARIABLE + " is not set; run scripts/pg-start.sh, or skip these tests with -PskipDb");
        }
        HikariConfig config = new HikariConfig();
        config.setJdbcUrl(url);
        config.setUsername(System.getenv("NAITE_TEST_JDBC_USER"));
        config.setPassword(System.getenv("NAITE_TEST_JDBC_PASSWORD"));
        config.addDataSourceProperty("currentSchema", schema);
        config.setMinimumIdle(1);
        config.setMaximumPoolSize(CONNECTIONS);
        dataSource = new HikariDataSource(config);
        execute("CREATE SCHEMA " + schema);
    }

    @Override
    public void afterAll(ExtensionContext context) throws SQLException {
        if (dataSource != null) {
            execute("DROP SCHEMA " + schema + " CASCADE");
            dataSource.close();
        }
    }

    public HikariDataSource dataSource() {
        return dataSource;
    }

    public void execute(String sql) throws SQLException {
        try (Connection connection = dataSource.getConnection();
                Statement statement = connection.createStatement()) {
            statement.execute(sql);
        }
    }
}
