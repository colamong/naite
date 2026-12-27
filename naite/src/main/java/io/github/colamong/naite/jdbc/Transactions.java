package io.github.colamong.naite.jdbc;

import java.sql.Connection;
import java.sql.SQLException;
import javax.sql.DataSource;

/** Where connections come from and who ends their transactions. */
interface Transactions {

    @FunctionalInterface
    interface Work<R> {
        R apply(Connection connection) throws SQLException;
    }

    /** Runs work that must take effect as a whole. */
    <R> R write(Work<R> work) throws SQLException;

    /**
     * Whether {@link #write} commits. If so, the work may commit together with its last statement, which saves a
     * round trip: the driver sends nothing for a commit when no transaction is open.
     */
    boolean commits();

    /** Runs a single statement. It takes effect as a whole without a transaction around it. */
    <R> R single(Work<R> work) throws SQLException;

    /** Takes a connection for each call and gives it back as it was. */
    static Transactions owned(DataSource dataSource) {
        return new Transactions() {
            @Override
            public boolean commits() {
                return true;
            }

            @Override
            public <R> R write(Work<R> work) throws SQLException {
                try (Connection connection = dataSource.getConnection()) {
                    boolean autoCommit = connection.getAutoCommit();
                    if (autoCommit) {
                        connection.setAutoCommit(false);
                    }
                    R result;
                    try {
                        result = work.apply(connection);
                        connection.commit();
                    } catch (SQLException | RuntimeException | Error e) {
                        undo(connection, autoCommit, e);
                        throw e;
                    }
                    if (autoCommit) {
                        connection.setAutoCommit(true);
                    }
                    return result;
                }
            }

            @Override
            public <R> R single(Work<R> work) throws SQLException {
                try (Connection connection = dataSource.getConnection()) {
                    if (connection.getAutoCommit()) {
                        return work.apply(connection);
                    }
                }
                return write(work); // Even a query leaves a transaction open.
            }
        };
    }

    /** Uses the caller's connection and leaves its transaction alone. */
    static Transactions joined(Connection connection) {
        return new Transactions() {
            @Override
            public boolean commits() {
                return false;
            }

            @Override
            public <R> R write(Work<R> work) throws SQLException {
                if (connection.getAutoCommit()) {
                    throw new IllegalStateException("turn auto-commit off before saving or pruning");
                }
                return work.apply(connection);
            }

            @Override
            public <R> R single(Work<R> work) throws SQLException {
                return work.apply(connection);
            }
        };
    }

    private static void undo(Connection connection, boolean autoCommit, Throwable failure) {
        try {
            connection.rollback();
            if (autoCommit) {
                connection.setAutoCommit(true);
            }
        } catch (SQLException e) {
            failure.addSuppressed(e);
        }
    }
}
