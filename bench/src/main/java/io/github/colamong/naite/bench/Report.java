package io.github.colamong.naite.bench;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Everything that was measured, and how it compares with the criteria in docs/design.md section 10.1. */
final class Report {

    record Measurement(String corpus, String metric, String contender, double value, String unit) {}

    /** @param limit the highest ratio that passes, or the lowest one if {@code atLeast} */
    record Verdict(
            int criterion,
            String corpus,
            String metric,
            double naite,
            String opponent,
            double opponentValue,
            double ratio,
            boolean atLeast,
            double limit,
            boolean passed) {}

    private static final List<String> SETTINGS = List.of(
            "server_version", "fsync", "synchronous_commit", "wal_sync_method", "shared_buffers",
            "default_toast_compression", "max_wal_size", "autovacuum");

    private final List<Measurement> measurements = new ArrayList<>();
    private final List<Verdict> verdicts = new ArrayList<>();

    synchronized void add(String corpus, String metric, String contender, double value, String unit) {
        measurements.add(new Measurement(corpus, metric, contender, value, unit));
        System.out.printf("%-60s %-28s %-16s %,16.1f %s%n", corpus, metric, contender, value, unit);
    }

    synchronized double value(String corpus, String metric, String contender) {
        return measurements.stream()
                .filter(m -> m.corpus().equals(corpus)
                        && m.metric().equals(metric)
                        && m.contender().equals(contender))
                .findFirst()
                .orElseThrow()
                .value();
    }

    /** Smaller is better: compares naite with the smallest value of the opponents. */
    void judgeAtMost(int criterion, String corpus, String metric, List<String> opponents, double limit) {
        String best = opponents.stream()
                .min(Comparator.comparingDouble(name -> value(corpus, metric, name)))
                .orElseThrow();
        judge(criterion, corpus, metric, "naite", best, false, limit);
    }

    /** Larger is better: compares naite with the largest value of the opponents. */
    void judgeAtLeast(int criterion, String corpus, String metric, List<String> opponents, double limit) {
        String best = opponents.stream()
                .max(Comparator.comparingDouble(name -> value(corpus, metric, name)))
                .orElseThrow();
        judge(criterion, corpus, metric, "naite", best, true, limit);
    }

    /** Judges the median of the ratios that were judged under this criterion so far. */
    synchronized void judgeMedianAtMost(int criterion, String metric, double limit) {
        List<Double> ratios = verdicts.stream()
                .filter(verdict -> verdict.criterion() == criterion)
                .map(Verdict::ratio)
                .sorted()
                .toList();
        int middle = ratios.size() / 2;
        double median = ratios.size() % 2 == 1 ? ratios.get(middle) : (ratios.get(middle - 1) + ratios.get(middle)) / 2;
        verdicts.add(new Verdict(
                criterion, "median of " + ratios.size() + " histories", metric, median, "best opponent", 1, median, false,
                limit, median <= limit));
    }

    synchronized void judge(
            int criterion, String corpus, String metric, String ours, String theirs, boolean atLeast, double limit) {
        double our = value(corpus, metric, ours);
        double their = value(corpus, metric, theirs);
        double ratio = our / their;
        boolean passed = atLeast ? ratio >= limit : ratio <= limit;
        verdicts.add(new Verdict(criterion, corpus, metric, our, theirs, their, ratio, atLeast, limit, passed));
    }

    void write(String suite, boolean quick) {
        Map<String, Object> document = new LinkedHashMap<>();
        document.put("suite", suite);
        document.put("quick", quick);
        document.put("measuredAt", LocalDateTime.now().toString());
        document.put("environment", environment());
        document.put("verdicts", verdicts);
        document.put("measurements", measurements);
        String time = DateTimeFormatter.ofPattern("yyyy-MM-dd-HHmmss").format(LocalDateTime.now());
        // Quick results are for development only and are not kept.
        Path directory = quick ? Path.of("bench", "build", "results") : Path.of("bench", "results");
        try {
            Files.createDirectories(directory);
            Path file = directory.resolve(time + "-" + suite + ".json");
            new ObjectMapper().writerWithDefaultPrettyPrinter().writeValue(file.toFile(), document);
            System.out.println("\n" + file);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        System.out.printf("%n| # | history | metric | naite | best opponent | ratio | limit | result |%n");
        System.out.println("|---|---|---|---|---|---|---|---|");
        for (Verdict v : verdicts) {
            System.out.printf(
                    "| %d | %s | %s | %,.1f | %s %,.1f | %.3f | %s %.2f | %s |%n",
                    v.criterion(), v.corpus(), v.metric(), v.naite(), v.opponent(), v.opponentValue(), v.ratio(),
                    v.atLeast() ? ">=" : "<=", v.limit(), v.passed() ? "pass" : "**FAIL**");
        }
    }

    private static Map<String, String> environment() {
        Map<String, String> environment = new LinkedHashMap<>();
        environment.put("commit", Corpus.git(Path.of("."), List.of("describe", "--always", "--dirty")).strip());
        environment.put("machine", output("sysctl", "-n", "machdep.cpu.brand_string"));
        environment.put("cpus", String.valueOf(Runtime.getRuntime().availableProcessors()));
        environment.put("os", System.getProperty("os.name") + " " + System.getProperty("os.version"));
        environment.put("java", System.getProperty("java.vm.version"));
        try (Database database = new Database("bench_environment", 1)) {
            for (String setting : SETTINGS) {
                environment.put("postgresql." + setting, database.text("SHOW " + setting));
            }
        }
        return environment;
    }

    private static String output(String... command) {
        try {
            Process process = new ProcessBuilder(command).start();
            return new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8).strip();
        } catch (IOException e) {
            return "unknown"; // sysctl exists on macOS only in this form.
        }
    }
}
