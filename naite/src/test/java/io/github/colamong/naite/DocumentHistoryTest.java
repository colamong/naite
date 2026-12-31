package io.github.colamong.naite;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.NavigableMap;
import java.util.Random;
import java.util.TreeMap;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.LongStream;
import org.junit.jupiter.api.Test;

class DocumentHistoryTest {

    private static final int HISTORIES = Boolean.getBoolean("naite.full") ? 10_000 : 500;
    private static final List<String> KEYS = List.of("a", "b");

    /** Few different lines, so that they repeat and there are several ways to pair them. */
    private static final List<String> LINES = List.of("x\n", "y\n", "x\r\n", "\n", "줄\n", "z");

    /** The model compares every version with the next one through the public API. */
    @Test
    void matchesComparingEveryVersion() {
        LongStream.range(0, HISTORIES).parallel().forEach(seed -> {
            try {
                check(new Random(seed));
            } catch (AssertionError | RuntimeException e) {
                throw new AssertionError("seed " + seed, e);
            }
        });
    }

    private static void check(Random random) {
        Naite naite = Naite.inMemory().build();
        NavigableMap<Long, Map<String, String>> kept = new TreeMap<>();
        Map<String, String> state = new HashMap<>();
        int versions = 2 + random.nextInt(20);
        for (long version = 1; version <= versions; version++) {
            String key = KEYS.get(random.nextInt(KEYS.size()));
            if (random.nextInt(8) == 0) {
                state.remove(key);
            } else {
                state.merge(key, text(random, 8), (old, other) -> random.nextInt(8) == 0 ? other : edit(random, old));
            }
            naite.save("b", version - 1, state);
            kept.put(version, Map.copyOf(state));
        }
        if (random.nextInt(3) == 0) {
            int keep = 1 + random.nextInt(versions);
            naite.prune("b", Retention.maxVersions(keep));
            kept.headMap((long) versions - keep, true).clear();
        }
        for (String key : KEYS) {
            assertThat(naite.versions("b", key))
                    .extracting(VersionInfo::version)
                    .isEqualTo(DocumentModel.changes(kept, key));
            kept.forEach((version, documents) -> {
                if (documents.containsKey(key)) {
                    assertThat(naite.blame("b", key, version))
                            .as("%s in version %d", key, version)
                            .extracting(BlamedLine::text, line -> line.changedIn().map(VersionInfo::version))
                            .containsExactlyElementsOf(DocumentModel.blame(kept, key, version).stream()
                                    .map(line -> tuple(line.text(), line.version()))
                                    .toList());
                }
            });
        }
    }

    private static String text(Random random, int maxLines) {
        return IntStream.range(0, random.nextInt(maxLines + 1))
                .mapToObj(i -> LINES.get(random.nextInt(LINES.size())))
                .collect(Collectors.joining());
    }

    /** Replaces a part, which need not start or end with a line. */
    private static String edit(Random random, String text) {
        int start = random.nextInt(text.length() + 1);
        int end = Math.min(text.length(), start + random.nextInt(5));
        return text.substring(0, start) + text(random, 2) + text.substring(end);
    }
}
