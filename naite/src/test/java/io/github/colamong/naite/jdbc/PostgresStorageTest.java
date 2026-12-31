package io.github.colamong.naite.jdbc;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.colamong.naite.Commit;
import io.github.colamong.naite.Naite;
import io.github.colamong.naite.Retention;
import io.github.colamong.naite.StorageContract;
import io.github.colamong.naite.TestDatabase;
import io.github.colamong.naite.spi.HistoryRow;
import io.github.colamong.naite.spi.StoredVersion;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.OptionalLong;
import java.util.Random;
import java.util.concurrent.atomic.AtomicLong;
import javax.sql.DataSource;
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

    /** Asking for a version that is gone must not cost as much as reading the bundle. */
    @Test
    void sendsNothingForAVersionThatDoesNotExist() {
        Naite naite = newNaite().build();
        naite.save(bundle, 0, Map.of("a", "1"));
        naite.save(bundle, 1, Map.of("a", "2"));
        naite.save(bundle, 2, Map.of("a", "3"));
        naite.prune(bundle, Retention.maxVersions(2));
        AtomicLong rows = new AtomicLong();
        PostgresStorage storage = new PostgresStorage(counting(DataSource.class, DATABASE.dataSource(), "next", rows));

        for (long missing : new long[] {1, 4, 0, -1}) {
            assertThat(storage.load(bundle, OptionalLong.of(missing))).isEmpty();
        }
        assertThat(rows).hasValue(0);
        assertThat(storage.load(bundle, OptionalLong.of(2))).isPresent();
        assertThat(storage.load(bundle, OptionalLong.of(3))).isPresent();
        assertThat(rows).hasPositiveValue();
    }

    /** Each question to the database costs a round trip. */
    @Test
    void followsADocumentInAFewQueries() {
        AtomicLong queries = new AtomicLong();
        Naite naite = Naite.jdbc(counting(DataSource.class, DATABASE.dataSource(), "executeQuery", queries))
                .build();
        for (int version = 0; version < 250; version++) {
            naite.save(bundle, version, Map.of("a", "text " + version));
        }

        queries.set(0);
        assertThat(naite.versions(bundle, "a")).hasSize(250);
        assertThat(queries).hasValueLessThanOrEqualTo(5);
        queries.set(0);
        assertThat(naite.blame(bundle, "a", 250)).hasSize(1);
        assertThat(queries).hasValueLessThanOrEqualTo(2);
    }

    /** A keyframe can be as large as a bundle, and a page of those would not fit into memory. */
    @Test
    void readsOldRowsUpToASize() {
        Naite naite = newNaite().build();
        Random random = new Random(1);
        for (int version = 0; version < 12; version++) {
            byte[] noise = new byte[750_000];
            random.nextBytes(noise);
            naite.save(bundle, version, Map.of("a", Base64.getEncoder().encodeToString(noise)));
        }

        List<HistoryRow> rows = new PostgresStorage(DATABASE.dataSource()).history(bundle, 11, 100);

        assertThat(rows).extracting(HistoryRow::version).startsWith(11L, 10L, 9L).doesNotContain(4L);
        assertThat(naite.versions(bundle, "a")).hasSize(12);
    }

    /** Only a row that is alone may be larger than a part. */
    @Test
    void readsALargeOldRowAlone() {
        Naite naite = newNaite().build();
        byte[] noise = new byte[4_500_000];
        new Random(1).nextBytes(noise);
        String large = Base64.getEncoder().encodeToString(noise);
        List<String> texts = List.of("one", large, "three", "four", "five");
        for (int version = 0; version < texts.size(); version++) {
            naite.save(bundle, version, Map.of("a", texts.get(version)));
        }
        PostgresStorage storage = new PostgresStorage(DATABASE.dataSource());

        assertThat(storage.history(bundle, 4, 9)).extracting(HistoryRow::version).containsExactly(4L, 3L);
        assertThat(storage.history(bundle, 2, 9)).extracting(HistoryRow::version).containsExactly(2L);
        assertThat(naite.versions(bundle, "a")).hasSize(5);
    }

    @Test
    void readsOldRowsUpToANumber() {
        Naite naite = newNaite().build();
        for (int version = 0; version < 6; version++) {
            naite.save(bundle, version, Map.of("a", "text " + version));
        }
        naite.prune(bundle, Retention.maxVersions(4));
        PostgresStorage storage = new PostgresStorage(DATABASE.dataSource());

        assertThat(storage.history(bundle, 5, 2)).extracting(HistoryRow::version).containsExactly(5L, 4L);
        assertThat(storage.history(bundle, 4, 9)).extracting(HistoryRow::version).containsExactly(4L, 3L);
        assertThat(storage.history(bundle, 2, 9)).isEmpty();
        assertThat(storage.history(bundle + "?", 1, 9)).isEmpty();
    }

    /** Counts the calls of a method on {@code target}, or on anything it returns, that did not return false. */
    private static <T> T counting(Class<T> type, Object target, String counted, AtomicLong calls) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] {type}, (self, method, args) -> {
            Object result = method.invoke(target, args);
            if (method.getName().equals(counted) && !Boolean.FALSE.equals(result)) {
                calls.incrementAndGet();
            }
            Class<?> returned = method.getReturnType();
            return result != null && returned.isInterface() && returned.getPackageName().equals("java.sql")
                    ? counting(returned, result, counted, calls)
                    : result;
        }));
    }

    @Test
    void pruningOnlyDeletesRows() throws SQLException {
        Naite naite = newNaite().build();
        for (int version = 0; version < 1000; version++) {
            Map<String, String> state = Map.of("a", "line " + version + "\n" + "x".repeat(3000), "b", "same");
            naite.save(bundle, version, state, Commit.by("tester"));
        }
        List<String> before = physicalRows(901);

        assertThat(naite.prune(bundle, Retention.maxVersions(100))).isEqualTo(900);

        assertThat(before).hasSize(99 + 2);
        assertThat(physicalRows(0)).isEqualTo(before);
        assertThat(naite.read(bundle, 901).documents().get("a")).startsWith("line 900\n");
    }

    @Test
    void anAgeAloneNeverCounts() throws SQLException {
        Naite naite = newNaite().build();
        naite.save(bundle, 0, Map.of("a", "1"));
        naite.save(bundle, 1, Map.of("a", "2"));
        long latest = 3_000_000_000L; // More than an int can count.
        DATABASE.execute("UPDATE naite_bundle SET head_version = " + latest + " WHERE name = '" + bundle + "'");

        assertThat(naite.prune(bundle, Retention.maxAge(Duration.ofDays(1)))).isZero();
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
