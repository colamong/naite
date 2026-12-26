package io.github.colamong.naite.bench;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.github.luben.zstd.Zstd;
import java.io.IOException;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/** What most teams write themselves: a table with the whole bundle as JSON in every row. */
final class SnapshotContender implements Contender {

    enum Format {
        /** PostgreSQL compresses the text itself. */
        TEXT("snapshot-text", "TEXT"),
        ZSTD("snapshot-zstd", "BYTEA STORAGE EXTERNAL");

        private final String label;
        private final String column;

        Format(String label, String column) {
            this.label = label;
            this.column = column;
        }
    }

    private static final int ZSTD_LEVEL = 3;
    private static final TypeReference<LinkedHashMap<String, String>> STATE = new TypeReference<>() {};

    /** Checks the expected version and saves in one statement. The primary key settles races. */
    private static final String SAVE = """
            INSERT INTO snapshot (bundle, version, created_at, author, message, state)
            SELECT ?, ?, now(), NULL, NULL, ?
             WHERE ? = COALESCE((SELECT max(version) FROM snapshot WHERE bundle = ?), 0)
            ON CONFLICT DO NOTHING""";

    private static final String LATEST =
            "SELECT state FROM snapshot WHERE bundle = ? ORDER BY version DESC LIMIT 1";
    private static final String READ = "SELECT state FROM snapshot WHERE bundle = ? AND version = ?";
    private static final String LIST =
            "SELECT version, created_at, author, message FROM snapshot WHERE bundle = ? ORDER BY version DESC";
    private static final String PRUNE = """
            DELETE FROM snapshot
             WHERE bundle = ? AND version <= (SELECT max(version) FROM snapshot WHERE bundle = ?) - ?""";

    private final Database database;
    private final Format format;
    private final ObjectMapper json = new ObjectMapper();

    SnapshotContender(Database database, Format format) {
        this.database = database;
        this.format = format;
    }

    @Override
    public String name() {
        return format.label;
    }

    @Override
    public void reset() {
        database.reset();
        database.execute("""
                CREATE TABLE snapshot (
                    bundle     TEXT        NOT NULL,
                    version    BIGINT      NOT NULL,
                    created_at TIMESTAMPTZ NOT NULL,
                    author     TEXT,
                    message    TEXT,
                    state      %s NOT NULL,
                    PRIMARY KEY (bundle, version)
                )""".formatted(format.column));
    }

    @Override
    public long save(String bundle, long expected, Map<String, String> state, Set<String> changedKeys) {
        return database.run(connection -> {
            try (PreparedStatement statement = connection.prepareStatement(SAVE)) {
                statement.setString(1, bundle);
                statement.setLong(2, expected + 1);
                if (format == Format.TEXT) {
                    statement.setString(3, json.writeValueAsString(state));
                } else {
                    statement.setBytes(3, Zstd.compress(json.writeValueAsBytes(state), ZSTD_LEVEL));
                }
                statement.setLong(4, expected);
                statement.setString(5, bundle);
                if (statement.executeUpdate() != 1) {
                    throw new IllegalStateException("version conflict");
                }
                return expected + 1;
            } catch (JsonProcessingException e) {
                throw new IllegalStateException(e);
            }
        });
    }

    @Override
    public Map<String, String> latest(String bundle) {
        return database.run(connection -> {
            try (PreparedStatement statement = connection.prepareStatement(LATEST)) {
                statement.setString(1, bundle);
                return state(statement);
            }
        });
    }

    @Override
    public Map<String, String> read(String bundle, long version) {
        return database.run(connection -> {
            try (PreparedStatement statement = connection.prepareStatement(READ)) {
                statement.setString(1, bundle);
                statement.setLong(2, version);
                return state(statement);
            }
        });
    }

    private Map<String, String> state(PreparedStatement statement) throws SQLException {
        try (ResultSet result = statement.executeQuery()) {
            if (!result.next()) {
                throw new IllegalStateException("no such version");
            }
            if (format == Format.TEXT) {
                return json.readValue(result.getString(1), STATE);
            }
            byte[] frame = result.getBytes(1);
            return json.readValue(Zstd.decompress(frame, Math.toIntExact(Zstd.getFrameContentSize(frame))), STATE);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    @Override
    public int list(String bundle) {
        return database.run(connection -> {
            try (PreparedStatement statement = connection.prepareStatement(LIST)) {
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

    @Override
    public void prune(String bundle, int keepLast) {
        database.run(connection -> {
            try (PreparedStatement statement = connection.prepareStatement(PRUNE)) {
                statement.setString(1, bundle);
                statement.setString(2, bundle);
                statement.setInt(3, keepLast);
                return statement.executeUpdate();
            }
        });
    }

    @Override
    public void vacuumIfDue() {
        database.vacuumIfDue();
    }

    @Override
    public long sizeBytes() {
        return database.sizeBytes();
    }

    @Override
    public void close() {
        database.close();
    }
}
