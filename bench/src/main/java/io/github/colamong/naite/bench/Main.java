package io.github.colamong.naite.bench;

import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * {@code ./gradlew :bench:run --args="snapshot [size|read|growth|write] [--quick]"}, or
 * {@code versus [size|speed|retention]}, or {@code document [follow|long]}.
 */
final class Main {

    private static final Function<Database, Contender> NAITE =
            database -> new NaiteContender(
                    database, NaiteContender.Input.WHOLE_STATE, NaiteContender.HeadCache.DEFAULT);
    private static final Function<Database, Contender> NAITE_NO_CACHE = database ->
            new NaiteContender(database, NaiteContender.Input.WHOLE_STATE, NaiteContender.HeadCache.OFF);
    private static final Function<Database, Contender> TEXT =
            database -> new SnapshotContender(database, SnapshotContender.Format.TEXT);
    private static final Function<Database, Contender> ZSTD =
            database -> new SnapshotContender(database, SnapshotContender.Format.ZSTD);
    private static final List<String> SNAPSHOTS = List.of("snapshot-text", "snapshot-zstd");

    private static final Function<Database, Contender> NAITE_CHANGES =
            database -> new NaiteContender(
                    database, NaiteContender.Input.CHANGES, NaiteContender.HeadCache.DEFAULT);
    private static final Function<Database, Contender> NAITE_CHANGES_NO_CACHE =
            database -> new NaiteContender(database, NaiteContender.Input.CHANGES, NaiteContender.HeadCache.OFF);
    private static final List<Function<Database, Contender>> TOOLS = List.of(
            database -> new JaversContender(database, JaversContender.Lookup.BY_DOCUMENT),
            database -> new JaversContender(database, JaversContender.Lookup.BY_COMMIT_PROPERTY),
            database -> new EnversContender(database, EnversContender.Strategy.DEFAULT),
            database -> new EnversContender(database, EnversContender.Strategy.VALIDITY));
    private static final List<String> TOOL_NAMES =
            List.of("javers-by-document", "javers-by-property", "envers-default", "envers-validity");

    private static final Map<String, List<String>> PARTS = Map.of(
            "snapshot", List.of("size", "read", "growth", "write"),
            "versus", List.of("size", "speed", "retention"),
            "document", List.of("follow", "long"));
    private static final String USAGE =
            "usage: snapshot [size|read|growth|write], versus [size|speed|retention] or document [follow|long]"
                    + " [--quick]";

    /** Hibernate reports its configuration at every start. Kept here because loggers are garbage collected. */
    private static final Logger HIBERNATE = Logger.getLogger("org.hibernate");

    private Main() {}

    public static void main(String[] args) {
        HIBERNATE.setLevel(Level.WARNING);
        Set<String> options = new HashSet<>(List.of(args));
        boolean quick = options.remove("--quick");
        String suite = PARTS.keySet().stream()
                .filter(options::remove)
                .findFirst()
                .orElseThrow(() -> new IllegalArgumentException(USAGE));
        if (!PARTS.get(suite).containsAll(options)) {
            throw new IllegalArgumentException(USAGE);
        }
        Set<String> parts = options.isEmpty() ? Set.copyOf(PARTS.get(suite)) : options;
        Report report = new Report();
        switch (suite) {
            case "snapshot" -> snapshot(report, parts, quick, options.isEmpty());
            case "versus" -> versus(report, parts, quick);
            default -> document(report, parts, quick);
        }
        report.write(suite, quick);
    }

    private static void snapshot(Report report, Set<String> parts, boolean quick, boolean all) {
        if (parts.contains("size")) {
            size(report, quick);
        }
        if (parts.contains("read")) {
            read(report, quick);
        }
        if (parts.contains("growth") && !(quick && all)) {
            growth(report, quick);
        }
        if (parts.contains("write")) {
            write(report, quick);
        }
    }

    private static void versus(Report report, Set<String> parts, boolean quick) {
        List<Function<Database, Contender>> contenders = new ArrayList<>(List.of(NAITE_CHANGES));
        contenders.addAll(TOOLS);
        if (parts.contains("size")) {
            List<Corpus> corpora = Corpus.load(quick ? Set.of(5, 8) : Set.of(1, 2, 3, 4, 5, 6, 7, 8, 9, 10));
            new SizeSuite(report, quick ? 5 : 50).run(corpora, contenders);
            for (Corpus corpus : corpora) {
                report.judgeAtMost(11, corpus.name(), SizeSuite.METRIC, TOOL_NAMES, 0.50);
            }
            report.judgeMedianAtMost(11, SizeSuite.METRIC, 0.25);
        }
        if (parts.contains("speed")) {
            List<Function<Database, Contender>> both = new ArrayList<>(contenders);
            both.add(1, NAITE_CHANGES_NO_CACHE);
            List<String> metrics =
                    List.of(ReadSuite.LATEST, ReadSuite.RANDOM, ReadSuite.LIST, ReadSuite.DIFF, ReadSuite.SAVE);
            for (Corpus corpus : Corpus.load(quick ? Set.of(5, 8) : Set.of(1, 5, 8, 9))) {
                new ReadSuite(report, 10, quick ? 1_000 : 10_000).run(corpus, both, metrics);
                for (String metric : metrics) {
                    report.judgeAtMost(12, corpus.name(), metric + " p99", TOOL_NAMES, 1);
                }
            }
        }
        if (parts.contains("retention")) {
            Corpus corpus = Corpus.load(11);
            new RetentionSuite(report, 100).run(corpus, contenders);
            for (String metric : List.of(RetentionSuite.READABLE, RetentionSuite.COMPARABLE)) {
                report.judge(13, corpus.name(), metric, "naite", RetentionSuite.EXPECTED, true, 1);
            }
        }
    }

    private static void document(Report report, Set<String> parts, boolean quick) {
        if (parts.contains("follow")) {
            for (Corpus corpus : Corpus.load(quick ? Set.of(5, 8) : Set.of(1, 5, 8, 9))) {
                new DocumentSuite(report, quick ? 20 : 200).run(corpus);
                String metric = DocumentSuite.METRIC + " p99";
                report.judge(
                        16, corpus.name(), metric, DocumentSuite.VERSIONS, DocumentSuite.READ_ALL, false, 1);
                report.judge(
                        16, corpus.name(), metric, DocumentSuite.BLAME, DocumentSuite.READ_FOR_BLAME, false, 1);
            }
        }
        if (parts.contains("long")) {
            for (Corpus corpus : Corpus.load(quick ? Set.of(5) : Set.of(1, 5, 11))) {
                new DocumentSuite(report, quick ? 5 : 20).runLong(corpus, quick ? 1_000 : 10_000);
            }
        }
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
            new ReadSuite(report, 10, quick ? 1_000 : 10_000)
                    .run(
                            corpus,
                            List.of(NAITE, NAITE_NO_CACHE, TEXT, ZSTD),
                            List.of(ReadSuite.LATEST, ReadSuite.RANDOM));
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
                    .run(corpus, List.of(NAITE, NAITE_NO_CACHE, TEXT, ZSTD));
            report.judgeAtLeast(6, corpus.name(), WriteSuite.METRIC, SNAPSHOTS, 0.7);
        }
    }
}
