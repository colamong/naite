package io.github.colamong.naite;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import io.github.colamong.naite.DocumentChange.Added;
import io.github.colamong.naite.DocumentChange.Modified;
import io.github.colamong.naite.DocumentChange.Removed;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import java.util.Random;
import java.util.TreeMap;
import org.junit.jupiter.api.Test;

class BundleDiffTest {

    @Test
    void comparesDocumentsThatAreNotSaved() {
        Naite naite = Naite.inMemory().build();
        naite.save("b", 0, Map.of("kept", "k", "edited", "old\n", "dropped", "d"));
        Snapshot latest = naite.latest("b").orElseThrow();

        BundleDiff diff = BundleDiff.between(latest.documents(), Map.of("kept", "k", "edited", "new\n", "extra", "e"));

        assertThat(diff.changes())
                .containsExactly(
                        Map.entry("dropped", new Removed("d")),
                        Map.entry("edited", new Modified("old\n", "new\n")),
                        Map.entry("extra", new Added("e")));
        assertThat(naite.versions("b")).hasSize(1);
    }

    @Test
    void everythingIsNewComparedWithNothing() {
        assertThat(BundleDiff.between(Map.of(), Map.of("a", "1")).changes())
                .containsExactly(Map.entry("a", new Added("1")));
        assertThat(BundleDiff.between(Map.of(), Map.of()).changes()).isEmpty();
    }

    @Test
    void agreesWithTheDifferenceBetweenTheVersionsThatAreSavedLater() {
        Random random = new Random(3);
        Naite naite = Naite.inMemory().build();
        for (int round = 0; round < 200; round++) {
            Map<String, String> before = randomDocuments(random);
            Map<String, String> after = randomDocuments(random);
            BundleDiff preview = BundleDiff.between(before, after);
            naite.save("b" + round, 0, before);
            naite.save("b" + round, 1, after);

            assertThat(naite.diff("b" + round, 1, 2)).isEqualTo(preview);
        }
    }

    private static Map<String, String> randomDocuments(Random random) {
        Map<String, String> documents = new HashMap<>();
        for (int i = random.nextInt(8); i > 0; i--) {
            documents.put("d" + random.nextInt(8), "text " + random.nextInt(3) + "\n");
        }
        return documents;
    }

    @Test
    void doesNotChangeWhenTheMapsChangeLater() {
        Map<String, String> after = new HashMap<>(Map.of("a", "2"));
        BundleDiff diff = BundleDiff.between(Map.of("a", "1"), after);
        after.put("a", "3");

        assertThat(diff.changes()).containsExactly(Map.entry("a", new Modified("1", "2")));
    }

    @Test
    void refusesNull() {
        Map<String, String> nothing = Map.of();
        Map<String, String> nullText = Collections.singletonMap("a", null);
        Map<String, String> nullKey = Collections.singletonMap(null, "text");

        assertThatIllegalArgumentException().isThrownBy(() -> BundleDiff.between(null, nothing));
        assertThatIllegalArgumentException().isThrownBy(() -> BundleDiff.between(nothing, null));
        assertThatIllegalArgumentException().isThrownBy(() -> BundleDiff.between(nullText, nothing));
        assertThatIllegalArgumentException().isThrownBy(() -> BundleDiff.between(Map.of("a", "1"), nullText));
        assertThatIllegalArgumentException().isThrownBy(() -> BundleDiff.between(nullKey, nothing));
        assertThatIllegalArgumentException().isThrownBy(() -> BundleDiff.between(nothing, nullKey));
    }

    @Test
    void tellsKeysApartEvenIfTheMapsDoNot() {
        Map<String, String> before = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        before.put("A", "same");
        Map<String, String> after = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        after.put("a", "same");

        assertThat(BundleDiff.between(before, after).changes())
                .containsExactly(Map.entry("A", new Removed("same")), Map.entry("a", new Added("same")));
        assertThat(BundleDiff.between(Map.of("A", "same"), after))
                .isEqualTo(BundleDiff.between(before, Map.of("a", "same")));
    }

    @Test
    void refusesKeysThatCannotBeSaved() {
        for (String key : new String[] {"", "a\0", "\uD800", "k".repeat(1025)}) {
            Map<String, String> documents = Map.of("?", "a", key, "b");
            assertThatIllegalArgumentException().isThrownBy(() -> BundleDiff.between(Map.of(), documents));
            assertThatIllegalArgumentException().isThrownBy(() -> BundleDiff.between(documents, Map.of()));
        }
    }
}
