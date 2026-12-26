package io.github.colamong.naite.jdbc;

import io.github.colamong.naite.HistoryModel;
import io.github.colamong.naite.Naite;
import io.github.colamong.naite.TestDatabase;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

/** Long random histories, compared byte by byte with full copies. */
class RandomHistoryFullTest {

    @RegisterExtension
    static final TestDatabase DATABASE = new TestDatabase();

    private static final int VERSIONS = 1_000;
    private static final int BUNDLES = Boolean.getBoolean("naite.full") ? 100 : 2;
    private static final int PARALLEL = 8;

    @Test
    void matchesFullCopies() throws Exception {
        Naite.createSchema(DATABASE.dataSource());
        Naite naite = Naite.jdbc(DATABASE.dataSource()).build();
        List<Future<?>> runs = new ArrayList<>();
        try (ExecutorService pool = Executors.newFixedThreadPool(PARALLEL)) {
            for (int i = 0; i < BUNDLES; i++) {
                long seed = 1_000 + i;
                runs.add(pool.submit(() -> new HistoryModel(naite, "random-" + seed, seed).run(VERSIONS)));
            }
        }
        for (Future<?> run : runs) {
            run.get();
        }
    }
}
