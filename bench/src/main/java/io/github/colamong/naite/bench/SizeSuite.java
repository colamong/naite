package io.github.colamong.naite.bench;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.Function;

/** How much disk each contender needs. Contenders run side by side, because time does not matter here. */
final class SizeSuite {

    static final String METRIC = "size";
    static final String WITH_APPLICATION_TABLES = "size with application tables";
    static final String NOT_VACUUMED = "size, never vacuumed";

    private static final int PARALLEL = 6;

    private final Report report;
    private final int bundles;

    SizeSuite(Report report, int bundles) {
        this.report = report;
        this.bundles = bundles;
    }

    void run(List<Corpus> corpora, List<Function<Database, Contender>> contenders) {
        List<Future<?>> runs = new ArrayList<>();
        try (ExecutorService pool = Executors.newFixedThreadPool(PARALLEL)) {
            for (Corpus corpus : corpora) {
                for (Function<Database, Contender> contender : contenders) {
                    String schema = "bench_size_" + runs.size();
                    runs.add(pool.submit(() -> measure(corpus, contender, schema, true)));
                    if (contender == contenders.getFirst()) { // naite
                        runs.add(pool.submit(() -> measure(corpus, contender, schema + "_dead", false)));
                    }
                }
            }
            for (Future<?> run : runs) {
                run.get();
            }
        } catch (InterruptedException | ExecutionException e) {
            throw new IllegalStateException(e);
        }
    }

    private void measure(Corpus corpus, Function<Database, Contender> factory, String schema, boolean vacuum) {
        Database database = new Database(schema, 1);
        try (Contender contender = factory.apply(database)) {
            contender.reset();
            database.disableAutovacuum();
            for (int version = 0; version < corpus.versions().size(); version++) {
                for (int bundle = 0; bundle < bundles; bundle++) {
                    contender.save(
                            "bundle-" + bundle, version, corpus.versions().get(version), corpus.changedKeys(version));
                }
                if (vacuum) {
                    contender.vacuumIfDue();
                }
            }
            report.add(corpus.name(), vacuum ? METRIC : NOT_VACUUMED, contender.name(), contender.historyBytes(), "B");
            if (contender.historyBytes() != contender.sizeBytes()) {
                report.add(corpus.name(), WITH_APPLICATION_TABLES, contender.name(), contender.sizeBytes(), "B");
            }
        }
    }
}
