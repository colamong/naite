package io.github.colamong.naite.bench;

import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Function;

/** How many versions per second many clients save to different bundles. */
final class WriteSuite {

    static final String METRIC = "saves per second";

    private static final int CLIENTS = 16;
    private static final int BUNDLES_PER_CLIENT = 4;

    private final Report report;
    private final Duration duration;
    private final int repetitions;

    WriteSuite(Report report, Duration duration, int repetitions) {
        this.report = report;
        this.duration = duration;
        this.repetitions = repetitions;
    }

    void run(Corpus corpus, List<Function<Database, Contender>> factories) {
        Map<String, List<Double>> rates = new LinkedHashMap<>();
        for (int repetition = 0; repetition < repetitions; repetition++) {
            for (Function<Database, Contender> factory : factories) {
                try (Contender contender = factory.apply(new Database("bench_write", CLIENTS))) {
                    contender.reset();
                    rates.computeIfAbsent(contender.name(), name -> new ArrayList<>()).add(rate(contender, corpus));
                }
            }
        }
        rates.forEach((contender, values) -> {
            List<Double> sorted = values.stream().sorted().toList();
            report.add(corpus.name(), METRIC, contender, sorted.get(sorted.size() / 2), "/s");
            report.add(corpus.name(), METRIC + ", slowest run", contender, sorted.getFirst(), "/s");
            report.add(corpus.name(), METRIC + ", fastest run", contender, sorted.getLast(), "/s");
        });
    }

    private double rate(Contender contender, Corpus corpus) {
        AtomicBoolean running = new AtomicBoolean(true);
        AtomicLong saves = new AtomicLong();
        List<Set<String>> changedKeys = new ArrayList<>();
        for (int i = 0; i < corpus.versions().size(); i++) {
            changedKeys.add(corpus.changedKeys(i));
        }
        try (ExecutorService clients = Executors.newFixedThreadPool(CLIENTS)) {
            List<Future<?>> futures = new ArrayList<>();
            for (int client = 0; client < CLIENTS; client++) {
                String name = "client-" + client + "-";
                futures.add(clients.submit(() -> save(contender, corpus, changedKeys, name, running, saves)));
            }
            Thread.sleep(duration.toMillis() / 10); // Warm up.
            long before = saves.get();
            long start = System.nanoTime();
            Thread.sleep(duration);
            double rate = (saves.get() - before) * 1e9 / (System.nanoTime() - start);
            running.set(false);
            for (Future<?> future : futures) {
                future.get();
            }
            return rate;
        } catch (InterruptedException | ExecutionException e) {
            running.set(false);
            throw new IllegalStateException(e);
        }
    }

    /** Replays the history forwards and backwards, so that every change is as large as a real one. */
    private static void save(
            Contender contender,
            Corpus corpus,
            List<Set<String>> changedKeys,
            String client,
            AtomicBoolean running,
            AtomicLong saves) {
        int last = corpus.versions().size() - 1;
        int position = 0;
        int step = 1;
        try {
            for (long version = 0; running.get(); version++) {
                Set<String> changed = version == 0 ? changedKeys.get(0) : changedKeys.get(Math.max(position, position - step));
                for (int bundle = 0; bundle < BUNDLES_PER_CLIENT; bundle++) {
                    contender.save(client + bundle, version, corpus.versions().get(position), changed);
                    saves.incrementAndGet();
                }
                if (position + step > last || position + step < 0) {
                    step = -step;
                }
                position += step;
            }
        } catch (RuntimeException e) {
            running.set(false);
            throw e;
        }
    }
}
