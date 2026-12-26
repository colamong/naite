package io.github.colamong.naite.bench;

import java.util.List;
import java.util.function.Function;

/** Whether old versions can be removed, and whether the others still work afterwards. */
final class RetentionSuite {

    static final String READABLE = "readable versions after pruning";
    static final String COMPARABLE = "comparable versions after pruning";
    static final String EXPECTED = "versions to keep";

    private final Report report;
    private final int keep;

    RetentionSuite(Report report, int keep) {
        this.report = report;
        this.keep = keep;
    }

    void run(Corpus corpus, List<Function<Database, Contender>> factories) {
        for (Function<Database, Contender> factory : factories) {
            try (Contender contender = factory.apply(new Database("bench_retention", 1))) {
                int readable = 0;
                int comparable = 0;
                if (contender.canPrune()) {
                    contender.reset();
                    int count = corpus.versions().size();
                    for (int i = 0; i < count; i++) {
                        contender.save("bundle", i, corpus.versions().get(i), corpus.changedKeys(i));
                    }
                    contender.prune("bundle", keep);
                    if (contender.list("bundle") != keep) {
                        throw new IllegalStateException(contender.name() + " kept another number of versions");
                    }
                    for (int version = count - keep + 1; version <= count; version++) {
                        var state = corpus.versions().get(version - 1);
                        if (contender.read("bundle", version).equals(state)) {
                            readable++;
                        }
                        if (contender.diff("bundle", version, count)
                                == Corpus.changedKeys(state, corpus.versions().getLast()).size()) {
                            comparable++;
                        }
                    }
                }
                report.add(corpus.name(), "can prune", contender.name(), contender.canPrune() ? 1 : 0, "(1 = yes)");
                report.add(corpus.name(), READABLE, contender.name(), readable, "versions");
                report.add(corpus.name(), COMPARABLE, contender.name(), comparable, "versions");
            }
        }
        report.add(corpus.name(), READABLE, EXPECTED, keep, "versions");
        report.add(corpus.name(), COMPARABLE, EXPECTED, keep, "versions");
    }
}
