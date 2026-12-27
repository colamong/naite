package io.github.colamong.naite.jdbc;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import io.github.colamong.naite.Changes;
import io.github.colamong.naite.Commit;
import io.github.colamong.naite.CorruptedVersionException;
import io.github.colamong.naite.Naite;
import io.github.colamong.naite.Retention;
import io.github.colamong.naite.Snapshot;
import io.github.colamong.naite.StorageException;
import io.github.colamong.naite.TestDatabase;
import io.github.colamong.naite.VersionConflictException;
import io.github.colamong.naite.internal.KnownText;
import io.github.colamong.naite.internal.RecentlyUsed;
import io.github.colamong.naite.spi.Head;
import io.github.colamong.naite.spi.HeadDoc;
import io.github.colamong.naite.spi.StoredVersion;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.OptionalLong;
import java.util.UUID;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

/** What is remembered may be out of date at any time, and nobody may notice. */
class HeadCacheTest {

    @RegisterExtension
    static final TestDatabase DATABASE = new TestDatabase();

    private final String bundle = "bundle-" + UUID.randomUUID();
    private final Naite naite = Naite.jdbc(DATABASE.dataSource()).build();
    private final Naite other = Naite.jdbc(DATABASE.dataSource()).build();
    private final Naite forgetful = Naite.jdbc(DATABASE.dataSource()).headCacheBytes(0).build();

    @BeforeAll
    static void createTables() {
        Naite.createSchema(DATABASE.dataSource());
    }

    @Test
    void noticesThatAnotherServerSaved() {
        naite.save(bundle, 0, Map.of("a", "1", "b", "1"));
        other.save(bundle, 1, Map.of("a", "2", "c", "1"));

        assertThatExceptionOfType(VersionConflictException.class)
                .isThrownBy(() -> naite.save(bundle, 1, Map.of("a", "lost")))
                .satisfies(e -> assertThat(e.actualVersion()).hasValue(2));
        assertThat(naite.latest(bundle).orElseThrow().documents()).isEqualTo(Map.of("a", "2", "c", "1"));
        naite.save(bundle, 2, Changes.builder().put("c", "2").build());

        assertThat(other.latest(bundle).orElseThrow().documents()).isEqualTo(Map.of("a", "2", "c", "2"));
        assertThat(forgetful.read(bundle, 1).documents()).isEqualTo(Map.of("a", "1", "b", "1"));
        assertThat(forgetful.read(bundle, 2).documents()).isEqualTo(Map.of("a", "2", "c", "1"));
    }

    /** The version, the time and even the text can be the same, but the rows have other numbers. */
    @Test
    void noticesThatTheBundleWasCreatedAgain() throws SQLException {
        Clock stopped = Clock.fixed(Instant.parse("2026-01-01T00:00:00Z"), ZoneOffset.UTC);
        Naite naite = Naite.jdbc(DATABASE.dataSource()).clock(stopped).build();
        Naite other = Naite.jdbc(DATABASE.dataSource()).clock(stopped).build();
        naite.save(bundle, 0, Map.of("a", "1"));

        DATABASE.execute("DELETE FROM naite_bundle WHERE name = '" + bundle + "'");
        assertThatExceptionOfType(VersionConflictException.class)
                .isThrownBy(() -> naite.save(bundle, 1, Map.of("a", "lost")))
                .satisfies(e -> assertThat(e.actualVersion()).hasValue(0));
        assertThat(naite.latest(bundle)).isEmpty();

        naite.save(bundle, 0, Map.of("a", "1"));
        DATABASE.execute("DELETE FROM naite_bundle WHERE name = '" + bundle + "'");
        other.save(bundle, 0, Map.of("a", "1"));
        assertThat(naite.save(bundle, 1, Map.of("a", "2"))).isEqualTo(2);
        assertThat(forgetful.read(bundle, 1).documents()).isEqualTo(Map.of("a", "1"));
        assertThat(forgetful.read(bundle, 2).documents()).isEqualTo(Map.of("a", "2"));
    }

    @Test
    void remembersNothingFromATransactionOfTheCaller() throws SQLException {
        naite.save(bundle, 0, Map.of("a", "1"));
        try (Connection connection = DATABASE.dataSource().getConnection()) {
            connection.setAutoCommit(false);
            Naite joined = naite.on(connection);
            joined.save(bundle, 1, Map.of("a", "undone"));
            assertThat(joined.latest(bundle).orElseThrow().documents()).isEqualTo(Map.of("a", "undone"));
            connection.rollback();
        }
        assertThat(naite.latest(bundle).orElseThrow().documents()).isEqualTo(Map.of("a", "1"));
        assertThat(naite.save(bundle, 1, Map.of("a", "2"))).isEqualTo(2);
        assertThat(forgetful.latest(bundle).orElseThrow().documents()).isEqualTo(Map.of("a", "2"));
    }

    /** Whoever lost must not apply its retention to the versions of the winner. */
    @Test
    void removesNothingWhenItSavesNothing() {
        Naite pruning = Naite.jdbc(DATABASE.dataSource()).retention(Retention.maxVersions(1)).build();
        pruning.save(bundle, 0, Map.of("a", "1"));
        other.save(bundle, 1, Map.of("a", "2"));
        other.save(bundle, 2, Map.of("a", "3"));

        assertThatExceptionOfType(VersionConflictException.class)
                .isThrownBy(() -> pruning.save(bundle, 1, Map.of("a", "lost")));
        assertThat(other.versions(bundle)).hasSize(3);

        assertThat(pruning.latest(bundle)).isPresent();
        pruning.save(bundle, 3, Map.of("a", "4"));
        assertThat(other.versions(bundle)).hasSize(1);
    }

    /** Nothing in the rows tells whose version it is, only who wrote them. */
    @Test
    void removesNothingWhenSomeoneElseSavedTheSame() {
        Clock stopped = Clock.fixed(Instant.parse("2026-01-01T00:00:00Z"), ZoneOffset.UTC);
        Naite pruning = Naite.jdbc(DATABASE.dataSource())
                .clock(stopped)
                .retention(Retention.maxVersions(1))
                .build();
        pruning.save(bundle, 0, Map.of("a", "1"));
        Naite.jdbc(DATABASE.dataSource()).clock(stopped).build().save(bundle, 1, Map.of("a", "2"));

        assertThatExceptionOfType(VersionConflictException.class)
                .isThrownBy(() -> pruning.save(bundle, 1, Map.of("a", "2")));

        assertThat(forgetful.read(bundle, 1).documents()).isEqualTo(Map.of("a", "1"));
    }

    /** A connection of a pool may still have settings from whoever used it before. */
    @Test
    void removesNothingWhateverIsSetOnTheConnection() throws SQLException {
        naite.save(bundle, 0, Map.of("a", "1"));
        HikariConfig config = new HikariConfig();
        DATABASE.dataSource().copyStateTo(config);
        config.setPoolName(null);
        config.setMaximumPoolSize(1);
        config.setConnectionInitSql("SELECT set_config('naite.saved', id::text, false) FROM naite_bundle WHERE name = '"
                + bundle + "'");
        try (HikariDataSource pool = new HikariDataSource(config)) {
            Naite pruning = Naite.jdbc(pool).retention(Retention.maxVersions(1)).build();
            assertThat(pruning.latest(bundle)).isPresent();
            other.save(bundle, 1, Map.of("a", "2"));

            assertThatExceptionOfType(VersionConflictException.class)
                    .isThrownBy(() -> pruning.save(bundle, 1, Map.of("a", "lost")));
        }
        assertThat(forgetful.read(bundle, 1).documents()).isEqualTo(Map.of("a", "1"));
    }

    @Test
    void refusesSerializableAsBefore() {
        naite.save(bundle, 0, Map.of("a", "1"));
        HikariConfig config = new HikariConfig();
        DATABASE.dataSource().copyStateTo(config);
        config.setPoolName(null);
        config.setTransactionIsolation("TRANSACTION_SERIALIZABLE");
        try (HikariDataSource pool = new HikariDataSource(config)) {
            for (Naite serializable : List.of(
                    Naite.jdbc(pool).build(),
                    Naite.jdbc(pool).retention(Retention.maxVersions(1)).build())) {
                assertThat(serializable.latest(bundle)).isPresent();
                assertThatIllegalStateException().isThrownBy(() -> serializable.save(bundle, 1, Map.of("a", "2")));
            }
        }
        assertThat(naite.versions(bundle)).hasSize(1);
    }

    /** Otherwise the row would stay as it is, and the new text would be nowhere. */
    @Test
    void refusesToReplaceADocumentThatIsGone() throws SQLException {
        naite.save(bundle, 0, Map.of("a", "1", "b", "1"));
        deleteDocument("a");

        for (Map<String, String> state : List.of(Map.of("a", "2", "b", "1"), Map.of("b", "1"))) {
            assertThatExceptionOfType(CorruptedVersionException.class)
                    .isThrownBy(() -> naite.save(bundle, 1, state));
        }
        assertThat(naite.versions(bundle)).hasSize(1);
    }

    /** The text would be stored under a key that nobody asked for. */
    @Test
    void refusesToReplaceADocumentWhoseKeyIsDamaged() throws SQLException {
        naite.save(bundle, 0, Map.of("a", "1"));
        DATABASE.execute("UPDATE naite_head SET doc_key = 'b' WHERE bundle_id = "
                + "(SELECT id FROM naite_bundle WHERE name = '" + bundle + "')");

        assertThatExceptionOfType(CorruptedVersionException.class)
                .isThrownBy(() -> naite.save(bundle, 1, Map.of("a", "2")));
        assertThat(naite.versions(bundle)).hasSize(1);
    }

    @Test
    void sendsNoDocumentsThatItKnows() throws SQLException {
        naite.save(bundle, 0, Map.of("a", "1", "b", "1"));
        assertThat(other.latest(bundle)).isPresent();
        deleteDocument("a");

        for (Naite knowing : List.of(naite, other)) {
            assertThat(knowing.latest(bundle).orElseThrow().documents()).isEqualTo(Map.of("a", "1", "b", "1"));
        }
        assertThatExceptionOfType(CorruptedVersionException.class).isThrownBy(() -> forgetful.latest(bundle));
    }

    /** A string that was decoded again would be another object. */
    @Test
    void decodesTheTextOfAVersionOnce() {
        naite.save(bundle, 0, Map.of("a", "1"));
        String text = text(naite);

        assertThat(text(naite)).isSameAs(text);
        assertThat(text(forgetful)).isEqualTo(text).isNotSameAs(text(forgetful));

        other.save(bundle, 1, Map.of("a", "2"), Commit.by("someone").message("else"));
        Snapshot second = naite.latest(bundle).orElseThrow();
        assertThat(second.documents()).isEqualTo(Map.of("a", "2"));

        // The same text again, but not the same version.
        other.save(bundle, 2, Map.of("a", "2"), Commit.by("me"));
        Snapshot third = naite.latest(bundle).orElseThrow();
        assertThat(third).isEqualTo(forgetful.latest(bundle).orElseThrow());
        assertThat(third.version()).isEqualTo(3);
        assertThat(third.author()).contains("me");
        assertThat(third.message()).isEmpty();
        assertThat(third.documents().get("a")).isSameAs(second.documents().get("a"));
    }

    /** Whoever has seen the damage must not be told afterwards that all is well. */
    @Test
    void forgetsTheTextOnceItFindsDamage() throws SQLException {
        naite.save(bundle, 0, Map.of("a", "1"));
        assertThat(text(naite)).isEqualTo("1");
        deleteDocument("a");

        assertThatExceptionOfType(CorruptedVersionException.class).isThrownBy(() -> naite.read(bundle, 1));
        assertThatExceptionOfType(CorruptedVersionException.class).isThrownBy(() -> naite.latest(bundle));
    }

    @Test
    void forgetsWhatItKnowsOnceATransactionOfTheCallerFindsDamage() throws SQLException {
        naite.save(bundle, 0, Map.of("a", "1"));
        assertThat(text(naite)).isEqualTo("1");
        deleteDocument("a");

        try (Connection connection = DATABASE.dataSource().getConnection()) {
            connection.setAutoCommit(false);
            Naite joined = naite.on(connection);
            assertThatExceptionOfType(CorruptedVersionException.class).isThrownBy(() -> joined.read(bundle, 1));
            connection.rollback();
        }
        assertThatExceptionOfType(CorruptedVersionException.class).isThrownBy(() -> naite.latest(bundle));
    }

    private String text(Naite reader) {
        return reader.latest(bundle).orElseThrow().documents().get("a");
    }

    @Test
    void readsAgainOnceDamagedRowsArePutRight() throws SQLException {
        naite.save(bundle, 0, Map.of("a", "1"));
        content("content || '\\x00'");
        assertThatExceptionOfType(CorruptedVersionException.class).isThrownBy(() -> other.latest(bundle));

        content("substring(content FOR octet_length(content) - 1)");

        assertThat(other.latest(bundle).orElseThrow().documents()).isEqualTo(Map.of("a", "1"));
    }

    /** Whoever repairs believes that the rows are damaged, so they have to be replaced whatever is remembered. */
    @Test
    void repairsWhatIsStored() throws SQLException {
        naite.save(bundle, 0, Map.of("a", "1", "b", "1"));
        DATABASE.execute("""
                INSERT INTO naite_head (bundle_id, doc_id, doc_key, content_hash, content_size, content)
                SELECT bundle_id, 99, 'unknown', content_hash, content_size, content
                  FROM naite_head WHERE doc_key = 'a' AND bundle_id = (SELECT id FROM naite_bundle WHERE name = '%s')"""
                .formatted(bundle));

        naite.repair(bundle, 1, Map.of("a", "2"), Commit.none());

        assertThat(forgetful.latest(bundle).orElseThrow().documents()).isEqualTo(Map.of("a", "2"));
        naite.save(bundle, 2, Map.of("a", "3"));
        assertThat(forgetful.latest(bundle).orElseThrow().documents()).isEqualTo(Map.of("a", "3"));
        assertThat(forgetful.read(bundle, 2).documents()).isEqualTo(Map.of("a", "2"));
    }

    @Test
    void reportsWhatIsWrongWithTheSave() {
        naite.save(bundle, 0, Map.of("a", "1"));

        assertThatIllegalArgumentException()
                .isThrownBy(() -> naite.save(bundle, 1, Changes.builder().remove("x").build()));
        other.save(bundle, 1, Map.of("a", "1", "x", "1"));
        assertThatExceptionOfType(VersionConflictException.class)
                .isThrownBy(() -> naite.save(bundle, 1, Changes.builder().remove("x").build()));
    }

    @Test
    void savesAgainAfterTheDatabaseRefusedASave() throws SQLException {
        naite.save(bundle, 0, Map.of("a", "1"));
        DATABASE.execute("ALTER TABLE naite_history ADD CONSTRAINT refused CHECK (author <> 'refused')");
        try {
            naite.save(bundle, 1, Map.of("a", "2"), Commit.by("refused"));
            assertThatExceptionOfType(StorageException.class).isThrownBy(() -> naite.save(bundle, 2, Map.of("a", "3")));
        } finally {
            DATABASE.execute("ALTER TABLE naite_history DROP CONSTRAINT refused");
        }
        assertThat(naite.save(bundle, 2, Map.of("a", "3"))).isEqualTo(3);
    }

    @Test
    void keepsWhatWasUsedLast() {
        RecentlyUsed<KnownHead> cache = cache(3 * (head(1_000).bytes() + RecentlyUsed.bytes("a")));
        for (String name : List.of("a", "b", "c")) {
            cache.put(name, head(1_000));
        }
        cache.get("a");
        cache.put("d", head(1_000));
        assertThat(cache.get("a")).isNotNull();
        assertThat(cache.get("b")).isNull();
        assertThat(cache.get("c")).isNotNull();

        cache.put("d", head(1_000)); // Instead of the old one, not on top of it.
        assertThat(cache.get("a")).isNotNull();

        cache.put("a", head(10_000));
        assertThat(cache.get("a")).as("too large, and the old one is out of date").isNull();
        assertThat(cache.get("c")).isNotNull();

        cache.forget("c");
        cache.put("e", head(1_000));
        cache.put("f", head(1_000));
        assertThat(cache.get("d")).isNotNull();
    }

    @Test
    void countsKeysAndMessagesToo() {
        String key = "k".repeat(1_000);
        String message = "글".repeat(1_000);
        Head head = new Head(1, Instant.EPOCH, new byte[32], Commit.by("a").message(message), 2, 0, 0);
        KnownHead known =
                new KnownHead(1, head, List.of(new HeadDoc(1, key, new byte[32], 0, 0)), Map.of(1, new byte[0]));
        assertThat(known.bytes()).isGreaterThan(3_000);

        RecentlyUsed<KnownHead> cache = cache(head(0).bytes() + 1_000);
        cache.put("short", head(0));
        cache.put("n".repeat(1_000), head(0));
        assertThat(cache.get("n".repeat(1_000))).isNull();
        assertThat(cache.get("short")).isNotNull();
    }

    @Test
    void countsWhatTheTextTakesInMemory() {
        naite.save(bundle, 0, Map.of("ascii", "a".repeat(10_000)));
        assertThat(knownText().bytes()).isBetween(10_000L, 11_000L);
        naite.save(bundle, 1, Map.of("korean", "글".repeat(10_000)));
        assertThat(knownText().bytes()).isBetween(20_000L, 21_000L);
    }

    @Test
    void countsBundlesWithoutDocuments() {
        naite.save(bundle, 0, Map.of());
        assertThat(knownText().bytes()).isGreaterThan(300);
    }

    /** A storage of someone else may use its arrays again. */
    @Test
    void keepsAHashOfItsOwn() {
        naite.save(bundle, 0, Map.of("a", "1"));
        StoredVersion stored = new PostgresStorage(DATABASE.dataSource())
                .load(bundle, OptionalLong.empty())
                .orElseThrow();
        KnownText known = KnownText.of(stored, naite.latest(bundle).orElseThrow());

        stored.head().stateHash()[0]++;

        assertThat(known.belongsTo(stored.head())).isFalse();
    }

    private KnownText knownText() {
        return KnownText.of(
                new PostgresStorage(DATABASE.dataSource()).load(bundle, OptionalLong.empty()).orElseThrow(),
                forgetful.latest(bundle).orElseThrow());
    }

    private static RecentlyUsed<KnownHead> cache(long maxBytes) {
        return new RecentlyUsed<>(maxBytes, KnownHead::bytes);
    }

    private static KnownHead head(int bytes) {
        return new KnownHead(
                1, Head.NEW, List.of(new HeadDoc(1, "a", new byte[0], bytes, bytes)), Map.of(1, new byte[bytes]));
    }

    @Test
    void refusesANegativeSize() {
        assertThatIllegalArgumentException()
                .isThrownBy(() -> Naite.jdbc(DATABASE.dataSource()).headCacheBytes(-1));
    }

    private void deleteDocument(String key) throws SQLException {
        DATABASE.execute("DELETE FROM naite_head WHERE doc_key = '" + key
                + "' AND bundle_id = (SELECT id FROM naite_bundle WHERE name = '" + bundle + "')");
    }

    private void content(String expression) throws SQLException {
        DATABASE.execute("UPDATE naite_head SET content = " + expression
                + " WHERE bundle_id = (SELECT id FROM naite_bundle WHERE name = '" + bundle + "')");
    }
}
