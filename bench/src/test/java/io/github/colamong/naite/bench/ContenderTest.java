package io.github.colamong.naite.bench;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.colamong.naite.VersionConflictException;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;
import org.junit.jupiter.api.condition.DisabledIfSystemProperty;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

/** A comparison with an opponent that gives wrong answers would mean nothing. */
@DisabledIfSystemProperty(named = "naite.skipDb", matches = "true")
class ContenderTest {

    static Stream<Contender> contenders() {
        return Stream.of(
                new NaiteContender(new Database("bench_test_state", 1), NaiteContender.Input.WHOLE_STATE,
                        NaiteContender.HeadCache.DEFAULT),
                new NaiteContender(new Database("bench_test_changes", 1), NaiteContender.Input.CHANGES,
                        NaiteContender.HeadCache.DEFAULT),
                new NaiteContender(new Database("bench_test_no_cache", 1), NaiteContender.Input.CHANGES,
                        NaiteContender.HeadCache.OFF),
                new SnapshotContender(new Database("bench_test_text", 1), SnapshotContender.Format.TEXT),
                new SnapshotContender(new Database("bench_test_zstd", 1), SnapshotContender.Format.ZSTD),
                new JaversContender(new Database("bench_test_javers1", 1), JaversContender.Lookup.BY_DOCUMENT),
                new JaversContender(new Database("bench_test_javers2", 1), JaversContender.Lookup.BY_COMMIT_PROPERTY),
                new EnversContender(new Database("bench_test_envers1", 1), EnversContender.Strategy.DEFAULT),
                new EnversContender(new Database("bench_test_envers2", 1), EnversContender.Strategy.VALIDITY));
    }

    @ParameterizedTest(autoCloseArguments = false)
    @MethodSource("contenders")
    void keepsEveryVersion(Contender contender) {
        Corpus corpus = Corpus.load(8);
        int count = corpus.versions().size();
        try {
            contender.reset();
            for (int i = 0; i < count; i++) {
                for (String bundle : Set.of("a", "b")) {
                    assertThat(contender.save(bundle, i, corpus.versions().get(i), corpus.changedKeys(i)))
                            .isEqualTo(i + 1);
                }
                contender.vacuumIfDue();
            }
            for (int i = 0; i < count; i++) {
                assertThat(contender.read("a", i + 1)).isEqualTo(corpus.versions().get(i));
            }
            assertThat(contender.latest("b")).isEqualTo(corpus.versions().getLast());
            assertThat(contender.list("a")).isEqualTo(count);
            Map<String, String> first = corpus.versions().getFirst();
            Map<String, String> last = corpus.versions().getLast();
            for (int i = 1; i < count; i++) {
                Map<String, String> state = corpus.versions().get(i - 1);
                assertThat(contender.diff("a", i, i + 1))
                        .isEqualTo(Corpus.changedKeys(state, corpus.versions().get(i)).size());
                assertThat(contender.diff("a", i, count)).isEqualTo(Corpus.changedKeys(state, last).size());
            }
            assertThat(contender.sizeBytes()).isPositive();
            assertThatThrownBy(() -> contender.save("a", count - 1, first, Set.of()))
                    .satisfiesAnyOf(
                            e -> assertThat(e).isInstanceOf(VersionConflictException.class),
                            e -> assertThat(e).hasMessage("version conflict"),
                            e -> assertThat(e).hasStackTraceContaining("duplicate key value violates unique constraint"));
            assertThat(contender.list("a")).isEqualTo(count);

            if (!contender.canPrune()) {
                return;
            }
            contender.prune("a", 10);
            assertThat(contender.list("a")).isEqualTo(10);
            assertThat(contender.list("b")).isEqualTo(count);
            assertThat(contender.read("a", count - 9)).isEqualTo(corpus.versions().get(count - 10));
        } finally {
            contender.close();
        }
    }
}
