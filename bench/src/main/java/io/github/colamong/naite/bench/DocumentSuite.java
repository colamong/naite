package io.github.colamong.naite.bench;

import io.github.colamong.naite.Changes;
import io.github.colamong.naite.Naite;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.HdrHistogram.Histogram;

/** How long it takes to follow one document into the past, on one connection when all data is in memory. */
final class DocumentSuite {

    static final String METRIC = "follow a document";
    static final String VERSIONS = "versions";
    static final String BLAME = "blame";
    static final String READ_ALL = "read-every-version";

    private static final String BUNDLE = "bundle";
    private static final int DIGITS = 3;
    private static final int PAGE = 20;

    private final Report report;
    private final int rounds;

    DocumentSuite(Report report, int rounds) {
        this.report = report;
        this.rounds = rounds;
    }

    /** Follows the document that changed most often. */
    void run(Corpus corpus) {
        String key = IntStream.range(0, corpus.versions().size())
                .mapToObj(corpus::changedKeys)
                .flatMap(Set::stream)
                .filter(corpus.versions().getLast()::containsKey)
                .collect(Collectors.groupingBy(Function.identity(), TreeMap::new, Collectors.counting()))
                .entrySet().stream()
                .max(Map.Entry.comparingByValue())
                .orElseThrow()
                .getKey();
        int latest = corpus.versions().size();
        try (Database database = new Database("bench_document", 1)) {
            Naite naite = empty(database);
            for (int version = 0; version < latest; version++) {
                naite.save(BUNDLE, version, corpus.versions().get(version));
            }
            database.execute("VACUUM ANALYZE");
            report.add(corpus.name(), "versions that changed it", "naite", naite.versions(BUNDLE, key).size(), "versions");
            // What an application does without this feature. It would still have to compare the texts that it reads.
            Runnable readAll = () -> IntStream.rangeClosed(1, latest)
                    .forEach(version -> naite.read(BUNDLE, version).documents().get(key));
            measure(corpus.name(), List.of(
                    new Task(VERSIONS, () -> naite.versions(BUNDLE, key)),
                    new Task(BLAME, () -> naite.blame(BUNDLE, key, latest)),
                    new Task(READ_ALL, readAll)));
        }
    }

    /**
     * Follows a document that hardly ever changes through a long history of the others, which is the worst case. Every
     * version changes one line of one document.
     */
    void runLong(Corpus corpus, int versions) {
        Map<String, String> state = new TreeMap<>(corpus.versions().getLast());
        List<String> keys = new ArrayList<>(state.keySet());
        String rare = keys.stream().max(Comparator.comparingInt(key -> state.get(key).length())).orElseThrow();
        keys.remove(rare);
        String other = keys.getFirst();
        String name = "%,d versions of %s".formatted(versions, corpus.name());
        try (Database database = new Database("bench_document", 1)) {
            Naite naite = empty(database);
            naite.save(BUNDLE, 0, state);
            Random random = new Random(1);
            for (int version = 1; version < versions; version++) {
                String key = version == versions / 2 ? rare : keys.get(random.nextInt(keys.size()));
                List<String> lines = new ArrayList<>(state.get(key).lines().toList());
                lines.set(random.nextInt(lines.size()), "Changed in version " + version + ".");
                state.put(key, String.join("\n", lines) + "\n");
                naite.save(BUNDLE, version, Changes.builder().put(key, state.get(key)).build());
            }
            database.execute("VACUUM ANALYZE");
            report.add(name, "documents", "naite", state.size(), "documents");
            measure(name, List.of(
                    new Task(VERSIONS, () -> naite.versions(BUNDLE, rare)),
                    new Task(BLAME, () -> naite.blame(BUNDLE, rare, versions)),
                    new Task("20-versions-of-another", () -> naite.versions(BUNDLE, other, Long.MAX_VALUE, PAGE)),
                    new Task("blame-another", () -> naite.blame(BUNDLE, other, versions))));
        }
    }

    private static Naite empty(Database database) {
        database.reset();
        Naite.createSchema(database.dataSource());
        return Naite.jdbc(database.dataSource()).build();
    }

    private record Task(String name, Runnable work) {}

    /** Takes turns, so that a slow moment of the machine hits every task. */
    private void measure(String history, List<Task> tasks) {
        List<Histogram> histograms = tasks.stream().map(task -> new Histogram(DIGITS)).toList();
        for (int round = -rounds / 5; round < rounds; round++) { // Negative rounds warm up.
            for (int i = 0; i < tasks.size(); i++) {
                long start = System.nanoTime();
                tasks.get(i).work().run();
                long nanos = System.nanoTime() - start;
                if (round >= 0) {
                    histograms.get(i).recordValue(nanos);
                }
            }
        }
        for (int i = 0; i < tasks.size(); i++) {
            String name = tasks.get(i).name();
            report.add(history, METRIC + " p50", name, histograms.get(i).getValueAtPercentile(50) / 1e3, "us");
            report.add(history, METRIC + " p99", name, histograms.get(i).getValueAtPercentile(99) / 1e3, "us");
        }
    }
}
