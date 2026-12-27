package io.github.colamong.naite.jdbc;

import static org.assertj.core.api.Assertions.assertThat;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import io.github.colamong.naite.Naite;
import io.github.colamong.naite.Retention;
import io.github.colamong.naite.Snapshot;
import io.github.colamong.naite.TestDatabase;
import io.github.colamong.naite.VersionConflictException;
import io.github.colamong.naite.VersionInfo;
import io.github.colamong.naite.VersionNotFoundException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

class PostgresConcurrencyTest {

    @RegisterExtension
    static final TestDatabase DATABASE = new TestDatabase();

    private static final int WRITERS = 32;
    private static final int ROUNDS = Boolean.getBoolean("naite.full") ? 10_000 : 200;

    private final String bundle = "bundle-" + UUID.randomUUID();
    private final Naite naite = Naite.jdbc(DATABASE.dataSource()).build();

    @BeforeAll
    static void createTables() {
        Naite.createSchema(DATABASE.dataSource());
    }

    @Test
    void onlyOneOfManyWritersWins() throws Exception {
        List<String> winners = new ArrayList<>();
        try (ExecutorService pool = Executors.newFixedThreadPool(WRITERS)) {
            for (long round = 0; round < ROUNDS; round++) { // Round 0 creates the bundle.
                winners.add(race(pool, naite, round, true));
            }
        }
        assertEveryVersionIsTheWinners(winners);
    }

    @Test
    void onlyOneOfManyWritersWinsUnderRepeatableRead() throws Exception {
        HikariConfig config = new HikariConfig();
        DATABASE.dataSource().copyStateTo(config);
        config.setPoolName(null);
        config.setTransactionIsolation("TRANSACTION_REPEATABLE_READ");
        List<String> winners = new ArrayList<>();
        try (HikariDataSource repeatableRead = new HikariDataSource(config);
                ExecutorService pool = Executors.newFixedThreadPool(WRITERS)) {
            Naite naite = Naite.jdbc(repeatableRead).build();
            for (long round = 0; round < 100; round++) {
                winners.add(race(pool, naite, round, false));
            }
        }
        assertEveryVersionIsTheWinners(winners);
    }

    /** Each server remembers the latest version, and all but one are wrong about it as soon as someone wins. */
    @Test
    void onlyOneOfManyServersWins() throws Exception {
        List<Naite> servers = Stream.generate(() -> Naite.jdbc(DATABASE.dataSource()).build())
                .limit(WRITERS)
                .toList();
        List<String> winners = new ArrayList<>();
        try (ExecutorService pool = Executors.newFixedThreadPool(WRITERS)) {
            for (long round = 0; round < ROUNDS; round++) {
                winners.add(race(pool, servers, round, true));
                servers.get((int) (round % WRITERS)).latest(bundle);
            }
        }
        assertEveryVersionIsTheWinners(winners);
    }

    private String race(ExecutorService pool, Naite naite, long expected, boolean knowsActual) throws Exception {
        return race(pool, Collections.nCopies(WRITERS, naite), expected, knowsActual);
    }

    /** Lets every writer save on top of the same version and returns the text of the only winner. */
    private String race(ExecutorService pool, List<Naite> servers, long expected, boolean knowsActual)
            throws Exception {
        List<Callable<String>> writers = new ArrayList<>();
        for (int i = 0; i < WRITERS; i++) {
            Naite naite = servers.get(i);
            String text = "round " + expected + " writer " + i;
            writers.add(() -> {
                try {
                    assertThat(naite.save(bundle, expected, Map.of("a", text))).isEqualTo(expected + 1);
                    return text;
                } catch (VersionConflictException e) {
                    if (knowsActual) {
                        assertThat(e.actualVersion()).hasValue(expected + 1);
                    }
                    return null;
                }
            });
        }
        List<String> winners = new ArrayList<>();
        for (Future<String> writer : pool.invokeAll(writers)) {
            if (writer.get() != null) {
                winners.add(writer.get());
            }
        }
        assertThat(winners).as("winners of round %d", expected).hasSize(1);
        return winners.getFirst();
    }

    private void assertEveryVersionIsTheWinners(List<String> winners) {
        assertThat(naite.versions(bundle)).hasSize(winners.size());
        for (int i = 0; i < winners.size(); i++) {
            assertThat(naite.read(bundle, i + 1).documents()).isEqualTo(Map.of("a", winners.get(i)));
        }
    }

    @Test
    void readersNeverSeeAMixOfVersions() throws Exception {
        Naite pruning = Naite.jdbc(DATABASE.dataSource()).retention(Retention.maxVersions(30)).build();
        pruning.save(bundle, 0, state(1));
        AtomicBoolean writing = new AtomicBoolean(true);
        try (ExecutorService pool = Executors.newFixedThreadPool(8)) {
            List<Future<Integer>> readers = new ArrayList<>();
            for (int i = 0; i < 8; i++) {
                readers.add(pool.submit(() -> readWhile(writing)));
            }
            try {
                for (long version = 1; version < 1500; version++) {
                    pruning.save(bundle, version, state(version + 1));
                }
            } finally {
                writing.set(false);
            }
            for (Future<Integer> reader : readers) {
                assertThat(reader.get()).isPositive();
            }
        }
    }

    private int readWhile(AtomicBoolean writing) {
        int read = 0;
        while (writing.get()) {
            Snapshot latest = naite.latest(bundle).orElseThrow();
            assertThat(latest.documents()).isEqualTo(state(latest.version()));

            List<VersionInfo> versions = naite.versions(bundle);
            for (int i = 1; i < versions.size(); i++) {
                assertThat(versions.get(i).version()).isEqualTo(versions.get(i - 1).version() - 1);
            }
            long version = versions.get(ThreadLocalRandom.current().nextInt(versions.size())).version();
            try {
                assertThat(naite.read(bundle, version).documents()).isEqualTo(state(version));
                read++;
            } catch (VersionNotFoundException e) {
                // It was pruned after it was listed.
                assertThat(version).isLessThan(naite.latest(bundle).orElseThrow().version() - 28);
            }
        }
        return read;
    }

    private static Map<String, String> state(long version) {
        String text = "version " + version + "\n" + "text ".repeat(500);
        return version % 3 == 0
                ? Map.of("always", text, "sometimes", "only in " + version)
                : Map.of("always", text, "same", "never changes");
    }
}
