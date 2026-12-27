package io.github.colamong.naite.jdbc;

import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.stream.Stream;

/** Fills the parameters of a statement from first to last. */
final class Parameters {

    /** The range of {@code timestamptz}. */
    private static final Instant EARLIEST = Instant.parse("-4713-11-24T00:00:00Z");
    private static final Instant LATEST = Instant.parse("+294276-12-31T23:59:59.999999Z");

    private final PreparedStatement statement;
    private int last;

    Parameters(PreparedStatement statement) {
        this.statement = statement;
    }

    void add(String value) throws SQLException {
        statement.setString(++last, value);
    }

    void add(long value) throws SQLException {
        statement.setLong(++last, value);
    }

    void add(int value) throws SQLException {
        statement.setInt(++last, value);
    }

    void add(boolean value) throws SQLException {
        statement.setBoolean(++last, value);
    }

    void add(byte[] value) throws SQLException {
        statement.setBytes(++last, value);
    }

    void add(Instant value) throws SQLException {
        statement.setObject(++last, value.atOffset(ZoneOffset.UTC));
    }

    /** Adds a time to compare others with. One that PostgreSQL cannot hold becomes {@code -infinity} or {@code infinity}. */
    void addBound(Instant value) throws SQLException {
        if (value.isBefore(EARLIEST)) {
            statement.setObject(++last, OffsetDateTime.MIN);
        } else if (value.isAfter(LATEST)) {
            statement.setObject(++last, OffsetDateTime.MAX);
        } else {
            add(value);
        }
    }

    void addTexts(List<String> values) throws SQLException {
        addArray("text", values.toArray());
    }

    void addIntegers(Stream<Integer> values) throws SQLException {
        addArray("integer", values.toArray());
    }

    void addBytes(Stream<byte[]> values) throws SQLException {
        addArray("bytea", values.toArray(byte[][]::new));
    }

    private void addArray(String type, Object[] values) throws SQLException {
        statement.setArray(++last, statement.getConnection().createArrayOf(type, values));
    }
}
