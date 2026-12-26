package io.github.colamong.naite.bench;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import java.util.Set;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** The histories must be the ones that docs/design.md section 10.2 fixed. Sizes there are rounded. */
class CorpusTest {

    @ParameterizedTest
    @CsvSource({
        "1, 100, 541, average", "2, 100, 505, average", "3, 100, 278, average", "4, 100, 107, average",
        "5, 100, 49, average", "6, 28, 84, average", "7, 70, 15, average", "8, 52, 6.5, average",
        "9, 100, 426, latest", "10, 100, 253, latest", "11, 1000, 1600, latest"
    })
    void matchesTheDesign(int id, int versions, double kilobytes, String measured) {
        Corpus corpus = Corpus.load(id);

        assertThat(corpus.versions()).hasSize(versions);
        double bytes = measured.equals("latest")
                ? Corpus.bytes(corpus.versions().getLast())
                : corpus.versions().stream().mapToLong(Corpus::bytes).average().orElseThrow();
        assertThat(bytes / 1000).isCloseTo(kilobytes, within(kilobytes * 0.04));
        assertThat(corpus.changedKeys(0)).isEqualTo(corpus.versions().getFirst().keySet());
    }

    @ParameterizedTest
    @CsvSource("8")
    void countsRemovedDocumentsAsChanged(int id) {
        Corpus corpus = Corpus.load(Set.of(id)).getFirst();
        for (int i = 1; i < corpus.versions().size(); i++) {
            var rebuilt = new java.util.HashMap<>(corpus.versions().get(i - 1));
            for (String key : corpus.changedKeys(i)) {
                String text = corpus.versions().get(i).get(key);
                if (text == null) {
                    rebuilt.remove(key);
                } else {
                    rebuilt.put(key, text);
                }
            }
            assertThat(rebuilt).isEqualTo(corpus.versions().get(i));
        }
    }
}
