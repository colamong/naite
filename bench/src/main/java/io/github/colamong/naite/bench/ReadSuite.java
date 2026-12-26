package io.github.colamong.naite.bench;

import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.function.Function;
import org.HdrHistogram.Histogram;

/** How long reads take on one connection when all data is in memory. */
final class ReadSuite {

    static final String LATEST = "read latest";
    static final String RANDOM = "read any version";
    static final String LIST = "list versions";
    static final String DIFF = "compare two versions";
    static final String SAVE = "save";

    private static final int ROUNDS = 20;
    /** A contender whose turn takes longer than this stops early, but not before its share of the minimum. */
    private static final Duration MAX_ROUND = Duration.ofSeconds(1);
    private static final int MIN_READS = 1_000;
    private static final int DIGITS = 3;

    private final Report report;
    private final int bundles;
    private final int reads;

    ReadSuite(Report report, int bundles, int reads) {
        this.report = report;
        this.bundles = bundles;
        this.reads = reads;
    }

    interface Operation {
        Object run(Contender contender, Random random);
    }

    void run(Corpus corpus, List<Function<Database, Contender>> factories, List<String> metrics) {
        List<Contender> contenders = new ArrayList<>();
        try {
            for (Function<Database, Contender> factory : factories) {
                contenders.add(filled("bench_read_" + contenders.size(), factory, corpus));
            }
            int versions = corpus.versions().size();
            Map<String, Operation> operations = new LinkedHashMap<>();
            operations.put(LATEST, (contender, random) -> contender.latest(bundle(random)));
            operations.put(RANDOM, (contender, random) -> contender.read(bundle(random), 1 + random.nextInt(versions)));
            operations.put(LIST, (contender, random) -> contender.list(bundle(random)));
            operations.put(DIFF, (contender, random) -> {
                int before = 1 + random.nextInt(versions - 1);
                return contender.diff(bundle(random), before, before + 1 + random.nextInt(versions - before));
            });
            Map<Contender, Replay> replays = new LinkedHashMap<>();
            contenders.forEach(contender -> replays.put(contender, new Replay(corpus)));
            operations.put(SAVE, (contender, random) -> replays.get(contender).save(contender, "saved"));
            metrics.forEach(metric -> measure(corpus.name(), metric, contenders, operations.get(metric)));
        } finally {
            contenders.forEach(Contender::close);
        }
    }

    private Contender filled(String schema, Function<Database, Contender> factory, Corpus corpus) {
        Database database = new Database(schema, 1);
        Contender contender = factory.apply(database);
        contender.reset();
        for (int version = 0; version < corpus.versions().size(); version++) {
            for (int bundle = 0; bundle < bundles; bundle++) {
                contender.save("bundle-" + bundle, version, corpus.versions().get(version), corpus.changedKeys(version));
            }
        }
        database.execute("VACUUM ANALYZE");
        return contender;
    }

    private String bundle(Random random) {
        return "bundle-" + random.nextInt(bundles);
    }

    /** Takes turns in small rounds, so that a slow moment of the machine hits every contender. */
    private void measure(String corpus, String metric, List<Contender> contenders, Operation operation) {
        Map<Contender, Histogram> histograms = new LinkedHashMap<>();
        for (Contender contender : contenders) {
            histograms.put(contender, new Histogram(DIGITS));
        }
        for (int round = -ROUNDS / 5; round < ROUNDS; round++) { // Negative rounds warm up.
            for (Contender contender : contenders) {
                Random random = new Random(round); // Everyone gets the same questions.
                long deadline = System.nanoTime() + MAX_ROUND.toNanos();
                for (int i = 0; i < reads / ROUNDS; i++) {
                    long start = System.nanoTime();
                    if (i >= MIN_READS / ROUNDS && start > deadline) {
                        break;
                    }
                    operation.run(contender, random);
                    long nanos = System.nanoTime() - start;
                    if (round >= 0) {
                        histograms.get(contender).recordValue(nanos);
                    }
                }
            }
        }
        histograms.forEach((contender, histogram) -> {
            report.add(corpus, metric + " p50", contender.name(), histogram.getValueAtPercentile(50) / 1e3, "us");
            report.add(corpus, metric + " p99", contender.name(), histogram.getValueAtPercentile(99) / 1e3, "us");
            report.add(corpus, metric + " samples", contender.name(), histogram.getTotalCount(), "times");
        });
    }

    /** Criterion 5: does reading get slower with ten times the history? */
    void growth(Corpus corpus, Function<Database, Contender> factory, int shortHistory) {
        int all = corpus.versions().size();
        Corpus newest = new Corpus(
                corpus.id(), corpus.name(), List.copyOf(corpus.versions().subList(all - shortHistory, all)));
        Corpus oldest =
                new Corpus(corpus.id(), corpus.name(), List.copyOf(corpus.versions().subList(0, shortHistory)));
        try (Contender recent = filled("bench_grow_0", factory, newest);
                Contender early = filled("bench_grow_1", factory, oldest);
                Contender full = filled("bench_grow_2", factory, corpus)) {
            // Any version of each. The documents of the full history are smaller on average.
            compare(corpus.name(), "any version", recent, shortHistory, full, all);
            // The same versions with the same documents. Only the history after them differs.
            compare(corpus.name(), "same versions", early, shortHistory, full, shortHistory);
        }
    }

    private void compare(
            String corpus, String what, Contender small, int smallVersions, Contender large, int largeVersions) {
        measure(corpus, what, List.of(new Renamed("100 versions", small), new Renamed("1000 versions", large)),
                (contender, random) -> contender.read(
                        bundle(random),
                        1 + random.nextInt(contender.name().equals("100 versions") ? smallVersions : largeVersions)));
    }
}
