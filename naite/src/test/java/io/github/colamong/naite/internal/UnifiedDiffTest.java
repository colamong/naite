package io.github.colamong.naite.internal;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.colamong.naite.DocumentChange;
import io.github.colamong.naite.DocumentChange.Modified;
import java.util.Map;
import java.util.Random;
import java.util.TreeMap;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

class UnifiedDiffTest {

    private static final int LINES = 10_000;

    private final Random random = new Random(1);
    private final Modified rewritten = new Modified(text(), text());

    @Test
    void comparesTheDocumentsOfAnOrdinaryBundleAsThoroughlyAsOneDocument() {
        assertThat(patch(13)).isEqualTo(patch(1).repeat(13)); // 260,000 lines
    }

    /** Many documents of a harmless size would otherwise take as long as a document far over the limit. */
    @Test
    void searchesLessInEachDocumentOfAVeryLargeBundle() {
        assertThat(patch(50).length()).isGreaterThan(50 * patch(1).length());
    }

    @Test
    void countsLinesAsItSplitsThem() {
        for (String text : new String[] {"", "a", "a\n", "\n\n", "a\n\nb"}) {
            assertThat(Differ.countLines(text)).as(text).isEqualTo(Differ.split(text).size());
        }
    }

    /** The patch of a bundle that has the same change in so many documents, without their names. */
    private String patch(int documents) {
        Map<String, DocumentChange> changes = new TreeMap<>();
        for (int i = 0; i < documents; i++) {
            changes.put("d" + i, rewritten);
        }
        return UnifiedDiff.of(changes).replaceAll("d\\d+", "d");
    }

    private String text() {
        return random.ints(LINES, 0, 2).mapToObj(i -> i + "\n").collect(Collectors.joining());
    }
}
