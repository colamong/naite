package io.github.colamong.naite.jdbc;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.colamong.naite.Commit;
import io.github.colamong.naite.Naite;
import io.github.colamong.naite.Retention;
import io.github.colamong.naite.StorageContract;
import io.github.colamong.naite.TestDatabase;
import io.github.colamong.naite.spi.HistoryRow;
import io.github.colamong.naite.spi.StoredVersion;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.OptionalLong;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

class PostgresStorageTest extends StorageContract {

    @RegisterExtension
    static final TestDatabase DATABASE = new TestDatabase();

    @BeforeAll
    static void createTables() {
        Naite.createSchema(DATABASE.dataSource());
    }

    @Override
    protected Naite.Builder newNaite() {
        return Naite.jdbc(DATABASE.dataSource());
    }

    @Test
    void readsNothingNewerThanTheKeyframe() {
        Naite naite = newNaite().build();
        for (long version = 0; version < 131; version++) {
            naite.save(bundle, version, Map.of("a", "x".repeat(20_000) + version));
        }

        StoredVersion stored = new PostgresStorage(DATABASE.dataSource())
                .load(bundle, OptionalLong.of(1))
                .orElseThrow();
        assertThat(stored.headDocs()).isEmpty();
        assertThat(stored.rows().getFirst().version()).isLessThan(131);
        assertThat(stored.rows()).filteredOn(HistoryRow::keyframe).containsExactly(stored.rows().getFirst());
        assertThat(stored.rows().getLast().version()).isEqualTo(1);
    }

    @Test
    void pruningOnlyDeletesRows() throws SQLException {
        Naite naite = newNaite().build();
        for (int version = 0; version < 1000; version++) {
            Map<String, String> state = Map.of("a", "line " + version + "\n" + "x".repeat(3000), "b", "same");
            naite.save(bundle, version, state, Commit.by("tester"));
        }
        List<String> before = physicalRows(901);

        assertThat(naite.prune(bundle, Retention.keepLast(100))).isEqualTo(900);

        assertThat(before).hasSize(99 + 2);
        assertThat(physicalRows(0)).isEqualTo(before);
        assertThat(naite.read(bundle, 901).documents().get("a")).startsWith("line 900\n");
    }

    /** Every row of the bundle from the given version with the transaction that wrote it. */
    private List<String> physicalRows(long fromVersion) throws SQLException {
        String sql = """
                SELECT concat_ws(' ', 'history', h.version, h.xmin, h.ctid, md5(h::text))
                  FROM naite_history h JOIN naite_bundle b ON b.id = h.bundle_id
                 WHERE b.name = ? AND h.version >= ?
                UNION ALL
                SELECT concat_ws(' ', 'head', d.doc_id, d.xmin, d.ctid, md5(d::text))
                  FROM naite_head d JOIN naite_bundle b ON b.id = d.bundle_id
                 WHERE b.name = ?
                 ORDER BY 1""";
        try (Connection connection = DATABASE.dataSource().getConnection();
                PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setString(1, bundle);
            statement.setLong(2, fromVersion);
            statement.setString(3, bundle);
            List<String> rows = new ArrayList<>();
            try (ResultSet result = statement.executeQuery()) {
                while (result.next()) {
                    rows.add(result.getString(1));
                }
            }
            return rows;
        }
    }
}
