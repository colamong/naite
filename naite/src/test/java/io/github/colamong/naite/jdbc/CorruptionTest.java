package io.github.colamong.naite.jdbc;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.assertj.core.api.Assertions.tuple;

import io.github.colamong.naite.BlamedLine;
import io.github.colamong.naite.Changes;
import io.github.colamong.naite.Commit;
import io.github.colamong.naite.CorruptedVersionException;
import io.github.colamong.naite.DocumentModel;
import io.github.colamong.naite.DocumentNotFoundException;
import io.github.colamong.naite.Naite;
import io.github.colamong.naite.NewerFormatException;
import io.github.colamong.naite.TestDatabase;
import io.github.colamong.naite.VersionInfo;
import io.github.colamong.naite.VersionNotFoundException;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.NavigableMap;
import java.util.Objects;
import java.util.Random;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

/** Whatever happens to the stored rows, a read returns the original text or fails. */
class CorruptionTest {

    @RegisterExtension
    static final TestDatabase DATABASE = new TestDatabase();

    private static final int ROUNDS = Boolean.getBoolean("naite.full") ? 10_000 : 300;
    private static final int PARALLEL = 8;
    private static final int VERSIONS = 60;

    /** One bundle for each thread, so that the row locks of two rounds never meet. */
    private static final BlockingQueue<String> BUNDLES = new ArrayBlockingQueue<>(PARALLEL);

    private static final List<Map<String, String>> STATES = new ArrayList<>();
    private static Naite naite;

    private enum Column {
        CONTENT("naite_head", "content"),
        CONTENT_HASH("naite_head", "content_hash"),
        CONTENT_SIZE("naite_head", "content_size"),
        DOCUMENT_KEY("naite_head", "doc_key"),
        DOCUMENT_ID("naite_head", "doc_id"),
        HEAD_HASH("naite_bundle", "head_hash"),
        PAYLOAD("naite_history", "payload"),
        STATE_HASH("naite_history", "state_hash"),
        KEYFRAME("naite_history", "keyframe");

        private final String table;
        private final String column;

        Column(String table, String column) {
            this.table = table;
            this.column = column;
        }
    }

    @BeforeAll
    static void saveHistory() {
        Naite.createSchema(DATABASE.dataSource());
        naite = Naite.jdbc(DATABASE.dataSource()).headCacheBytes(0).build(); // The rows change behind its back.
        Random random = new Random(1);
        Map<String, String> state = new HashMap<>();
        for (int version = 0; version < VERSIONS; version++) {
            String key = "doc-" + random.nextInt(5);
            if (state.size() > 2 && random.nextInt(6) == 0) {
                state.remove(state.keySet().iterator().next());
            } else {
                state.merge(key, text(random, 60), (old, more) -> old.length() > 3000 ? more : old + text(random, 3));
            }
            STATES.add(Map.copyOf(state));
        }
        for (int i = 0; i < PARALLEL; i++) {
            String bundle = "damaged-" + i;
            for (int version = 0; version < VERSIONS; version++) {
                naite.save(bundle, version, STATES.get(version));
            }
            BUNDLES.add(bundle);
        }
    }

    private static String text(Random random, int lines) {
        StringBuilder text = new StringBuilder();
        for (int i = 0; i < lines; i++) {
            text.append("줄 ").append(random.nextInt(50)).append(" of the document\n");
        }
        return text.toString();
    }

    @Test
    void neverReturnsWrongContent() throws Exception {
        List<Future<?>> runs = new ArrayList<>();
        try (ExecutorService pool = Executors.newFixedThreadPool(PARALLEL)) {
            for (int round = 0; round < ROUNDS; round++) {
                long seed = round;
                runs.add(pool.submit(() -> {
                    String bundle = BUNDLES.take();
                    try {
                        damageAndRead(bundle, seed);
                    } finally {
                        BUNDLES.add(bundle);
                    }
                    return null;
                }));
            }
        }
        for (Future<?> run : runs) {
            run.get();
        }
    }

    /** The damage is rolled back, so that every round starts from the same rows. */
    private static void damageAndRead(String bundle, long seed) throws SQLException {
        Random random = new Random(seed);
        String damage = "nothing";
        try (Connection connection = DATABASE.dataSource().getConnection()) {
            connection.setAutoCommit(false);
            try {
                damage = damage(connection, bundle, random);
                Naite joined = naite.on(connection);
                checkReads(joined, bundle, random, STATES);
                switch (random.nextInt(4)) {
                    case 0 -> checkSave(joined, bundle, random);
                    case 1 -> checkRepair(joined, bundle, random);
                    default -> {}
                }
            } catch (AssertionError | RuntimeException | OutOfMemoryError e) {
                throw new AssertionError("seed " + seed + ", damaged " + damage, e);
            } finally {
                connection.rollback();
            }
        }
    }

    private static void checkReads(Naite joined, String bundle, Random random, List<Map<String, String>> states) {
        int latest = states.size();
        try {
            assertThat(joined.latest(bundle).orElseThrow().documents()).isEqualTo(states.getLast());
        } catch (CorruptedVersionException | NewerFormatException expected) {
            // Detected.
        }
        for (int i = 0; i < 5; i++) {
            int version = 1 + random.nextInt(latest);
            int other = 1 + random.nextInt(latest);
            try {
                assertThat(joined.read(bundle, version).documents()).isEqualTo(states.get(version - 1));
            } catch (CorruptedVersionException | NewerFormatException expected) {
                // Detected.
            }
            checkDocument(joined, bundle, "doc-" + random.nextInt(5), version, states);
            try {
                Map<String, String> before = states.get(version - 1);
                Map<String, String> after = states.get(other - 1);
                assertThat(joined.diff(bundle, version, other).changes().keySet())
                        .isEqualTo(changedKeys(before, after));
            } catch (CorruptedVersionException | NewerFormatException expected) {
                // Detected.
            }
        }
    }

    private static void checkDocument(
            Naite joined, String bundle, String key, int version, List<Map<String, String>> states) {
        NavigableMap<Long, Map<String, String>> model = new TreeMap<>();
        states.forEach(state -> model.put(model.size() + 1L, state));
        try {
            assertThat(joined.versions(bundle, key, version, 3))
                    .extracting(VersionInfo::version)
                    .isEqualTo(DocumentModel.changes(model.headMap((long) version, true), key).stream()
                            .limit(3)
                            .toList());
        } catch (CorruptedVersionException | NewerFormatException expected) {
            // Detected.
        }
        try {
            assertThat(joined.blame(bundle, key, version))
                    .extracting(BlamedLine::text, line -> line.changedIn().map(VersionInfo::version))
                    .containsExactlyElementsOf(DocumentModel.blame(model, key, version).stream()
                            .map(line -> tuple(line.text(), line.version()))
                            .toList());
        } catch (DocumentNotFoundException e) {
            assertThat(states.get(version - 1)).doesNotContainKey(key);
        } catch (CorruptedVersionException | NewerFormatException expected) {
            // Detected.
        }
    }

    private static Set<String> changedKeys(Map<String, String> before, Map<String, String> after) {
        Set<String> keys = new HashSet<>(before.keySet());
        keys.addAll(after.keySet());
        keys.removeIf(key -> Objects.equals(before.get(key), after.get(key)));
        return keys;
    }

    /** Saving on top of damaged rows must not turn the damage into a version that looks right. */
    private static void checkSave(Naite joined, String bundle, Random random) {
        Map<String, String> state = new HashMap<>(STATES.getLast());
        String key = "doc-" + random.nextInt(5);
        state.put(key, "새 내용 " + random.nextInt());
        try {
            joined.save(bundle, VERSIONS, Changes.builder().put(key, state.get(key)).build());
        } catch (CorruptedVersionException | NewerFormatException expected) {
            return;
        }
        List<Map<String, String>> states = new ArrayList<>(STATES);
        states.add(state);
        checkReads(joined, bundle, random, states);
    }

    /** A repair always works, and every version reads afterwards as it did before. */
    private static void checkRepair(Naite joined, String bundle, Random random) {
        List<Integer> readable = readable(joined, bundle);
        Map<String, String> state = Map.of("doc-1", "고친 내용 " + random.nextInt(), "doc-new", "추가");

        assertThat(joined.repair(bundle, VERSIONS, state, Commit.by("repair"))).isEqualTo(VERSIONS + 1);

        assertThat(joined.latest(bundle).orElseThrow().documents()).isEqualTo(state);
        assertThat(readable(joined, bundle)).isEqualTo(readable);
        assertThat(joined.save(bundle, VERSIONS + 1, STATES.getFirst())).isEqualTo(VERSIONS + 2);
        assertThat(joined.read(bundle, VERSIONS + 1).documents()).isEqualTo(state);
        assertThat(joined.read(bundle, VERSIONS + 2).documents()).isEqualTo(STATES.getFirst());
    }

    private static List<Integer> readable(Naite joined, String bundle) {
        List<Integer> readable = new ArrayList<>();
        for (int version = 1; version <= VERSIONS; version++) {
            try {
                assertThat(joined.read(bundle, version).documents()).isEqualTo(STATES.get(version - 1));
                readable.add(version);
            } catch (CorruptedVersionException | NewerFormatException expected) {
                // Detected.
            }
        }
        return readable;
    }

    @Test
    void repairsABundleThatCannotBeSavedAnyMore() throws SQLException {
        String bundle = "to-repair";
        naite.save(bundle, 0, Map.of("a", "one", "b", "same"));
        naite.save(bundle, 1, Map.of("a", "two", "b", "same"));
        update(bundle, "UPDATE naite_head SET content = '\\x00' WHERE doc_key = 'a' AND bundle_id = ?");
        Map<String, String> state = Map.of("a", "three", "b", "same");
        assertThatExceptionOfType(CorruptedVersionException.class).isThrownBy(() -> naite.save(bundle, 2, state));

        long damaged = naite.versions(bundle).getFirst().version();
        assertThat(naite.repair(bundle, damaged, state, Commit.none())).isEqualTo(3);

        assertThat(naite.latest(bundle).orElseThrow().documents()).isEqualTo(state);
        assertThatExceptionOfType(CorruptedVersionException.class).isThrownBy(() -> naite.read(bundle, 2));
        assertThat(naite.save(bundle, 3, Map.of("a", "four"))).isEqualTo(4);
        assertThat(naite.read(bundle, 3).documents()).isEqualTo(state);
    }

    /** Pruning removes only the oldest versions, so a version between others can only be lost. */
    @Test
    void doesNotMistakeALostVersionForAPrunedOne() throws SQLException {
        String bundle = "lost-row";
        for (int version = 0; version < 4; version++) {
            naite.save(bundle, version, Map.of("a", "text " + version));
        }
        update(bundle, "DELETE FROM naite_history WHERE version = 1 AND bundle_id = ?");
        update(bundle, "DELETE FROM naite_history WHERE version = 3 AND bundle_id = ?");

        assertThatExceptionOfType(CorruptedVersionException.class).isThrownBy(() -> naite.read(bundle, 3));
        for (long missing : new long[] {1, 5}) {
            assertThatExceptionOfType(VersionNotFoundException.class).isThrownBy(() -> naite.read(bundle, missing));
        }
        assertThatExceptionOfType(CorruptedVersionException.class).isThrownBy(() -> naite.versions(bundle, "a"));
    }

    /** What a repair left behind stays damaged. It must neither be passed over in silence nor hide what is sound. */
    @Test
    void followsADocumentUpToTheDamage() throws SQLException {
        String bundle = "followed";
        for (int version = 0; version < 4; version++) {
            naite.save(bundle, version, Map.of("a", "same\ntext " + version));
        }
        update(bundle, "UPDATE naite_bundle SET head_hash = sha256('damage') WHERE id = ?");
        naite.repair(bundle, 4, Map.of("a", "same\ntext 4"), Commit.none());
        naite.save(bundle, 5, Map.of("a", "same\ntext 5"));

        assertThat(naite.versions(bundle, "a", 6, 1)).extracting(VersionInfo::version).containsExactly(6L);
        assertThatExceptionOfType(CorruptedVersionException.class)
                .isThrownBy(() -> naite.versions(bundle, "a"))
                .satisfies(e -> assertThat(e.bundle()).hasValue(bundle));
        assertThatExceptionOfType(CorruptedVersionException.class).isThrownBy(() -> naite.blame(bundle, "a", 6));
        assertThat(naite.versions(bundle, "a", 3, 9)).extracting(VersionInfo::version).containsExactly(3L, 2L, 1L);
        assertThat(naite.blame(bundle, "a", 3))
                .extracting(line -> line.changedIn().orElseThrow().version())
                .containsExactly(1L, 3L);
    }

    /** Damage must not cost more than the versions that need the damaged row. */
    @Test
    void readsEveryVersionThatDoesNotNeedTheDamagedRow() throws SQLException {
        String bundle = "partly-damaged";
        for (int version = 0; version < 5; version++) {
            naite.save(bundle, version, Map.of("a", "text " + version, "same", "same"));
        }
        update(bundle, "UPDATE naite_history SET payload = '\\x00' WHERE version = 3 AND bundle_id = ?");

        for (int version = 1; version <= 3; version++) {
            int damaged = version;
            assertThatExceptionOfType(CorruptedVersionException.class).isThrownBy(() -> naite.read(bundle, damaged));
        }
        assertThat(naite.read(bundle, 4).documents()).containsEntry("a", "text 3");
        assertThat(naite.latest(bundle).orElseThrow().documents()).containsEntry("a", "text 4");
        assertThat(naite.diff(bundle, 4, 5).changes()).containsOnlyKeys("a");
        assertThat(naite.versions(bundle)).hasSize(5);
        assertThat(naite.save(bundle, 5, Map.of("a", "text 5"))).isEqualTo(6);
        assertThat(naite.read(bundle, 5).documents()).containsEntry("a", "text 4");
    }

    /** Without the name, the caller of a job over many bundles would not know what to repair. */
    @Test
    void namesTheDamagedBundle() throws SQLException {
        String bundle = "named";
        naite.save(bundle, 0, Map.of("a", "one"));
        naite.save(bundle, 1, Map.of("a", "two"));
        update(bundle, "UPDATE naite_history SET payload = '\\x02' WHERE bundle_id = ?");
        assertThatExceptionOfType(NewerFormatException.class)
                .isThrownBy(() -> naite.read(bundle, 1))
                .satisfies(e -> assertThat(e.bundle()).hasValue(bundle))
                .withMessageContaining("'named'");
        update(bundle, "UPDATE naite_head SET content = '\\x00' WHERE bundle_id = ?");

        List<ThrowingCallable> calls = List.of(
                () -> naite.latest(bundle),
                () -> naite.read(bundle, 2),
                () -> naite.diff(bundle, 2, 2),
                () -> naite.restore(bundle, 2, 2),
                () -> naite.save(bundle, 2, Map.of("a", "three")));
        for (ThrowingCallable call : calls) {
            assertThatExceptionOfType(CorruptedVersionException.class)
                    .isThrownBy(call)
                    .satisfies(e -> assertThat(e.bundle()).hasValue(bundle))
                    .withMessageContaining("'named'");
        }
    }

    /** A new document must not get the number of a row that is deleted in the same statement. */
    @Test
    void repairsWhenDocumentNumbersAreDamaged() throws SQLException {
        for (String damage : List.of(
                "UPDATE naite_head SET doc_id = 3 WHERE doc_id = 1 AND bundle_id = ?",
                "UPDATE naite_head SET doc_id = -2147483647 WHERE doc_id = 2 AND bundle_id = ?",
                "UPDATE naite_head SET doc_id = 2147483647 WHERE doc_id = 2 AND bundle_id = ?",
                "UPDATE naite_bundle SET next_doc_id = 2147483647 WHERE id = ?",
                "UPDATE naite_bundle SET next_doc_id = -1 WHERE id = ?")) {
            String bundle = "numbers-" + damage.hashCode();
            Map<String, String> first = Map.of("a", "one", "b", "two");
            Map<String, String> repaired = Map.of("a", "three", "b", "two", "c", "new");
            naite.save(bundle, 0, first);
            update(bundle, damage);

            assertThat(naite.repair(bundle, 1, repaired, Commit.none())).as(damage).isEqualTo(2);
            Map<String, String> next = Map.of("b", "four", "d", "new");
            assertThat(naite.save(bundle, 2, next)).as(damage).isEqualTo(3);

            assertThat(naite.read(bundle, 1).documents()).as(damage).isEqualTo(first);
            assertThat(naite.read(bundle, 2).documents()).as(damage).isEqualTo(repaired);
            assertThat(naite.read(bundle, 3).documents()).as(damage).isEqualTo(next);
        }
    }

    @Test
    void repairDoesNotHideADamagedSize() throws SQLException {
        String bundle = "negative-size";
        naite.save(bundle, 0, Map.of("a", "1"));
        update(bundle, "UPDATE naite_head SET content_size = -2147483647 WHERE bundle_id = ?");
        assertThatExceptionOfType(CorruptedVersionException.class).isThrownBy(() -> naite.read(bundle, 1));

        naite.repair(bundle, 1, Map.of("a", "2"), Commit.none());

        assertThatExceptionOfType(CorruptedVersionException.class).isThrownBy(() -> naite.read(bundle, 1));
    }

    private static void update(String bundle, String sql) throws SQLException {
        try (Connection connection = DATABASE.dataSource().getConnection();
                PreparedStatement statement = connection.prepareStatement(
                        sql.replace("?", "(SELECT id FROM naite_bundle WHERE name = ?)"))) {
            statement.setString(1, bundle);
            assertThat(statement.executeUpdate()).isEqualTo(1);
        }
    }

    private static String damage(Connection connection, String bundle, Random random) throws SQLException {
        Column target = Column.values()[random.nextInt(Column.values().length)];
        String idColumn = target.table.equals("naite_bundle") ? "id" : "bundle_id";
        String rowsOfBundle = " FROM " + target.table + " WHERE " + idColumn
                + " = (SELECT id FROM naite_bundle WHERE name = '" + bundle + "') ORDER BY ctid";
        try (Statement statement =
                        connection.createStatement(ResultSet.TYPE_SCROLL_INSENSITIVE, ResultSet.CONCUR_READ_ONLY);
                ResultSet rows = statement.executeQuery("SELECT " + target.column + rowsOfBundle)) {
            rows.last();
            int count = rows.getRow();
            rows.absolute(1 + random.nextInt(count));
            Object value = rows.getObject(1);
            int row = rows.getRow();
            rows.absolute(1 + random.nextInt(count));
            Object other = rows.getObject(1);
            Object changed = switch (value) {
                case byte[] bytes -> damaged(bytes, (byte[]) other, random);
                case Integer number -> damaged(number, random);
                case String text -> random.nextBoolean() ? text + "x" : "doc-" + random.nextInt(9);
                case Boolean flag -> !flag;
                default -> throw new IllegalStateException("unexpected type");
            };
            try (PreparedStatement update = connection.prepareStatement("UPDATE " + target.table + " SET "
                    + target.column + " = ? WHERE ctid = (SELECT ctid" + rowsOfBundle + " OFFSET ? LIMIT 1)")) {
                update.setObject(1, changed);
                update.setInt(2, row - 1);
                assertThat(update.executeUpdate()).isEqualTo(1);
            }
            return target + " of row " + row;
        }
    }

    private static int damaged(int number, Random random) {
        return switch (random.nextInt(4)) {
            case 0 -> number + 1;
            case 1 -> Math.max(0, number - 1);
            case 2 -> random.nextInt();
            default -> Integer.MAX_VALUE - random.nextInt(20);
        };
    }

    private static byte[] damaged(byte[] bytes, byte[] other, Random random) {
        byte[] changed = bytes.clone();
        int position = random.nextInt(bytes.length);
        switch (random.nextInt(5)) {
            case 0 -> changed[position] ^= (byte) (1 << random.nextInt(8));
            case 1 -> changed[position] = (byte) random.nextInt();
            case 2 -> changed = Arrays.copyOf(bytes, position);
            case 3 -> {
                changed = Arrays.copyOf(bytes, bytes.length + 1 + random.nextInt(20));
                Arrays.fill(changed, bytes.length, changed.length, (byte) random.nextInt());
            }
            default -> changed = other;
        }
        return changed;
    }
}
