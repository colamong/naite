package io.github.colamong.naite;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.assertj.core.api.Assertions.tuple;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.NavigableMap;
import java.util.Random;
import java.util.TreeMap;

/** Drives a bundle with random operations and compares it with full copies kept in memory. */
public final class HistoryModel {

    private static final int KEYS = 12;

    private final Naite naite;
    private final String bundle;
    private final long seed;
    private final Random random;
    private final NavigableMap<Long, Map<String, String>> kept = new TreeMap<>();
    private long latest;

    public HistoryModel(Naite naite, String bundle, long seed) {
        this.naite = naite;
        this.bundle = bundle;
        this.seed = seed;
        this.random = new Random(seed);
    }

    /** Saves the given number of versions, reading and pruning in between, then checks every kept version. */
    public void run(int versions) {
        try {
            for (int i = 0; i < versions; i++) {
                save();
                if (random.nextInt(10) == 0) {
                    checkVersion(randomKeptVersion());
                }
                if (random.nextInt(40) == 0) {
                    prune(1 + random.nextInt(60));
                }
            }
            checkAll();
        } catch (AssertionError | RuntimeException e) {
            throw new AssertionError("seed " + seed + ", bundle " + bundle + ", latest version " + latest, e);
        }
    }

    public void checkAll() {
        assertThat(naite.versions(bundle).stream().map(VersionInfo::version))
                .containsExactlyElementsOf(kept.descendingKeySet());
        for (long version : kept.keySet()) {
            checkVersion(version);
            checkDiff(version, randomKeptVersion());
        }
        for (int i = 0; i < KEYS; i++) {
            checkDocument(key(i));
        }
        assertThat(naite.latest(bundle).orElseThrow().documents()).isEqualTo(kept.lastEntry().getValue());
        if (kept.firstKey() > 1) {
            assertThatExceptionOfType(VersionNotFoundException.class)
                    .isThrownBy(() -> naite.read(bundle, kept.firstKey() - 1));
        }
    }

    private void checkVersion(long version) {
        assertThat(naite.read(bundle, version).documents()).as("version %d", version).isEqualTo(kept.get(version));
    }

    private void checkDiff(long before, long after) {
        assertThat(naite.diff(bundle, before, after))
                .as("diff of %d and %d", before, after)
                .isEqualTo(naite.diff(kept.get(before), kept.get(after)));
    }

    private void checkDocument(String key) {
        List<Long> changes = DocumentModel.changes(kept, key);
        assertThat(naite.versions(bundle, key)).as(key).extracting(VersionInfo::version).isEqualTo(changes);
        long from = randomKeptVersion();
        assertThat(naite.versions(bundle, key, from, 3))
                .as("%s from %d", key, from)
                .extracting(VersionInfo::version)
                .isEqualTo(changes.stream().filter(version -> version <= from).limit(3).toList());
        for (long version : List.of(from, latest)) {
            if (kept.get(version).containsKey(key)) {
                assertThat(naite.blame(bundle, key, version))
                        .as("%s in version %d", key, version)
                        .extracting(BlamedLine::text, line -> line.changedIn().map(VersionInfo::version))
                        .containsExactlyElementsOf(DocumentModel.blame(kept, key, version).stream()
                                .map(line -> tuple(line.text(), line.version()))
                                .toList());
            }
        }
    }

    private static String key(int number) {
        return "문서 " + number + ".md";
    }

    private void save() {
        Map<String, String> state = new HashMap<>(latest == 0 ? Map.of() : kept.get(latest));
        if (random.nextInt(4) == 0) {
            int edits = random.nextInt(KEYS);
            for (int i = 0; i < edits; i++) {
                edit(state);
            }
            latest = naite.save(bundle, latest, state);
        } else {
            Changes.Builder changes = Changes.builder();
            Map<String, String> edited = new HashMap<>(state);
            edit(edited);
            edited.forEach((key, text) -> {
                if (!text.equals(state.get(key))) {
                    changes.put(key, text);
                }
            });
            state.keySet().stream().filter(key -> !edited.containsKey(key)).forEach(changes::remove);
            state.clear();
            state.putAll(edited);
            latest = naite.save(bundle, latest, changes.build());
        }
        kept.put(latest, state);
    }

    private void edit(Map<String, String> state) {
        String key = key(random.nextInt(KEYS));
        String text = state.get(key);
        if (text != null && random.nextInt(6) == 0) {
            state.remove(key);
        } else if (text == null || random.nextInt(8) == 0) {
            state.put(key, words(random.nextInt(400)));
        } else {
            int position = text.offsetByCodePoints(0, random.nextInt(text.codePointCount(0, text.length()) + 1));
            int end = random.nextBoolean() ? position : text.length() - (text.length() - position) / 2;
            if (end < text.length() && Character.isLowSurrogate(text.charAt(end))) {
                end++;
            }
            state.put(key, text.substring(0, position) + words(random.nextInt(6)) + text.substring(end));
        }
    }

    private String words(int count) {
        String[] vocabulary = {"버전", "문서", "delta", "나이테 ", "\n", "\r\n", "😀", "a", " ", "저장소를 바꾼다. ", "\0"};
        StringBuilder text = new StringBuilder();
        for (int i = 0; i < count; i++) {
            text.append(vocabulary[random.nextInt(vocabulary.length)]).append(random.nextInt(100));
        }
        return text.toString();
    }

    private void prune(int keep) {
        List<Long> expired = new ArrayList<>(kept.headMap(latest - keep, true).keySet());
        assertThat(naite.prune(bundle, Retention.maxVersions(keep))).isEqualTo(expired.size());
        expired.forEach(kept::remove);
    }

    private long randomKeptVersion() {
        return kept.firstKey() + random.nextLong(latest - kept.firstKey() + 1);
    }
}
