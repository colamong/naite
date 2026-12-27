package io.github.colamong.naite.jdbc;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.colamong.naite.Changes;
import io.github.colamong.naite.Naite;
import io.github.colamong.naite.Retention;
import io.github.colamong.naite.TestDatabase;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.UUID;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

class BoundaryTest {

    @RegisterExtension
    static final TestDatabase DATABASE = new TestDatabase();

    private static final int MAX_DOCUMENT = 16 * 1024 * 1024;

    private final Naite naite = Naite.jdbc(DATABASE.dataSource()).build();
    private final String bundle = "bundle-" + UUID.randomUUID();

    @BeforeAll
    static void createTables() {
        Naite.createSchema(DATABASE.dataSource());
    }

    /** Saves the states one after another and expects to read each of them back. */
    private void assertKept(List<Map<String, String>> states) {
        for (int i = 0; i < states.size(); i++) {
            assertThat(naite.save(bundle, i, states.get(i))).isEqualTo(i + 1);
        }
        for (int i = 0; i < states.size(); i++) {
            // Not isEqualTo, which would print 16 MiB when it fails.
            assertThat(naite.read(bundle, i + 1).documents().equals(states.get(i))).as("version %d", i + 1).isTrue();
        }
        assertThat(naite.latest(bundle).orElseThrow().documents().equals(states.getLast())).isTrue();
    }

    @Test
    void keepsEmptyBundles() {
        assertKept(List.of(Map.of(), Map.of("a", "text"), Map.of(), Map.of(), Map.of("a", "")));
        assertThat(naite.diff(bundle, 1, 3).changes()).isEmpty();
        assertThat(naite.prune(bundle, Retention.maxVersions(2))).isEqualTo(3);
        assertThat(naite.read(bundle, 4).documents()).isEmpty();
    }

    @Test
    void keepsDocumentsThatGrowFromNothingAndShrinkBack() {
        String large = randomText(1024 * 1024);
        assertKept(List.of(Map.of("a", ""), Map.of("a", large), Map.of("a", ""), Map.of("a", "x"), Map.of("a", large)));
    }

    @Test
    void keepsTheLargestDocument() {
        String largest = randomText(MAX_DOCUMENT);
        String edited = "y" + largest.substring(1, MAX_DOCUMENT / 2) + "z" + largest.substring(MAX_DOCUMENT / 2 + 1);
        assertKept(List.of(Map.of("a", largest), Map.of("a", edited), Map.of("a", "short"), Map.of("a", largest)));
    }

    @Test
    void keepsTenThousandDocuments() {
        Map<String, String> first = new HashMap<>();
        for (int i = 0; i < 10_000; i++) {
            first.put("folder/" + i + ".md", "document " + i);
        }
        Map<String, String> second = new HashMap<>(first);
        second.replaceAll((key, text) -> text + " edited");
        assertKept(List.of(first, second, Map.of(), first));
        assertThat(naite.save(bundle, 4, Changes.builder().put("folder/1.md", "one").build())).isEqualTo(5);
        assertThat(naite.diff(bundle, 4, 5).changes()).containsOnlyKeys("folder/1.md");
    }

    @Test
    void keepsTheLongestNames() {
        String longest = "가".repeat(341) + "a"; // 1,024 bytes of UTF-8
        String name = "나".repeat(341) + "b";
        naite.save(name, 0, Map.of(longest, "1", longest.substring(1), "2"));
        naite.save(name, 1, Map.of(longest, "3"));
        assertThat(naite.read(name, 1).documents()).isEqualTo(Map.of(longest, "1", longest.substring(1), "2"));
        assertThat(naite.read(name, 2).documents()).isEqualTo(Map.of(longest, "3"));
    }

    /** Hardly compressible, so that nothing hides the real sizes. */
    private static String randomText(int length) {
        Random random = new Random(5);
        StringBuilder text = new StringBuilder(length);
        while (text.length() < length) {
            text.append((char) (' ' + random.nextInt(95)));
        }
        return text.toString();
    }
}
