package io.github.colamong.naite.bench;

import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.function.Function;

/** {@code ./gradlew :bench:run --args="snapshot [size|read|growth|write] [--quick]"} */
final class Main {

    private static final Function<Database, Contender> NAITE =
            database -> new NaiteContender(database, NaiteContender.Input.WHOLE_STATE);
    private static final Function<Database, Contender> TEXT =
            database -> new SnapshotContender(database, SnapshotContender.Format.TEXT);
    private static final Function<Database, Contender> ZSTD =
            database -> new SnapshotContender(database, SnapshotContender.Format.ZSTD);
    private static final List<String> SNAPSHOTS = List.of("snapshot-text", "snapshot-zstd");

    private Main() {}

    public static void main(String[] args) {
        Set<String> options = Set.of(args);
        boolean quick = options.contains("--quick");
        if (!options.contains("snapshot")) {
            throw new IllegalArgumentException("usage: snapshot [size|read|growth|write] [--quick]");
        }
        boolean all = List.of("size", "read", "growth", "write").stream().noneMatch(options::contains);
        Report report = new Report();
        if (all || options.contains("size")) {
            size(report, quick);
        }
        if (all || options.contains("read")) {
            read(report, quick);
        }
        if ((all && !quick) || options.contains("growth")) {
            growth(report, quick);
        }
        if (all || options.contains("write")) {
            write(report, quick);
        }
        report.write("snapshot", quick);
    }

    private static void size(Report report, boolean quick) {
        List<Corpus> corpora = Corpus.load(quick ? Set.of(5, 8) : Set.of(1, 2, 3, 4, 5, 6, 7, 8, 9, 10));
        new SizeSuite(report, quick ? 5 : 50).run(corpora, List.of(NAITE, TEXT, ZSTD));
        for (Corpus corpus : corpora) {
            switch (corpus.id()) {
                case 6 -> { /* Published without a criterion. */ }
                case 7, 8 -> report.judgeAtMost(2, corpus.name(), SizeSuite.METRIC, SNAPSHOTS, 0.20);
                default -> report.judgeAtMost(1, corpus.name(), SizeSuite.METRIC, SNAPSHOTS, 0.05);
            }
        }
    }

    private static void read(Report report, boolean quick) {
        for (Corpus corpus : Corpus.load(quick ? Set.of(5, 8) : Set.of(1, 2, 3, 4, 5, 7, 8, 9, 10))) {
            new ReadSuite(report, 10, quick ? 1_000 : 10_000).run(corpus, List.of(NAITE, TEXT, ZSTD));
            report.judgeAtMost(3, corpus.name(), ReadSuite.LATEST + " p99", SNAPSHOTS, 1.5);
            if (corpus.versions().size() == 100) {
                report.judgeAtMost(4, corpus.name(), ReadSuite.RANDOM + " p99", SNAPSHOTS, 3);
            }
        }
    }

    private static void growth(Report report, boolean quick) {
        Corpus corpus = Corpus.load(11);
        new ReadSuite(report, 2, quick ? 1_000 : 10_000).growth(corpus, NAITE, 100);
        for (String metric : List.of("any version p99", "same versions p99")) {
            report.judge(5, corpus.name(), metric, "1000 versions", "100 versions", false, 1.5);
        }
    }

    private static void write(Report report, boolean quick) {
        for (Corpus corpus : Corpus.load(quick ? Set.of(8) : Set.of(1, 5, 8))) {
            new WriteSuite(report, Duration.ofSeconds(quick ? 3 : 60), quick ? 1 : 5)
                    .run(corpus, List.of(NAITE, TEXT, ZSTD));
            report.judgeAtLeast(6, corpus.name(), WriteSuite.METRIC, SNAPSHOTS, 0.7);
        }
    }
}
