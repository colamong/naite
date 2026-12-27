package io.github.colamong.naite;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatNullPointerException;

import io.github.colamong.naite.DocumentChange.Added;
import io.github.colamong.naite.DocumentChange.Modified;
import io.github.colamong.naite.DocumentChange.Removed;
import java.time.Instant;
import java.util.AbstractMap;
import java.util.AbstractSet;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Random;
import java.util.Set;
import java.util.SortedMap;
import java.util.TreeMap;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.Test;

class BundleDiffTest {

    private static final Naite NAITE = Naite.inMemory().build();

    @Test
    void comparesDocumentsThatAreNotSaved() {
        Naite naite = Naite.inMemory().build();
        naite.save("b", 0, Map.of("kept", "k", "edited", "old\n", "dropped", "d"));
        Snapshot latest = naite.latest("b").orElseThrow();

        BundleDiff diff = NAITE.diff(latest.documents(), Map.of("kept", "k", "edited", "new\n", "extra", "e"));

        assertThat(diff.changes())
                .containsExactly(
                        Map.entry("dropped", new Removed("d")),
                        Map.entry("edited", new Modified("old\n", "new\n")),
                        Map.entry("extra", new Added("e")));
        assertThat(naite.versions("b")).hasSize(1);
    }

    @Test
    void printsKeysWithoutText() {
        assertThat(NAITE.diff(Map.of("a", "secret"), Map.of("b", "secret"))).hasToString("BundleDiff[changes=2 [a, b]]");
        Map<String, String> many = IntStream.range(10, 25).boxed().collect(Collectors.toMap(i -> "k" + i, i -> "secret"));
        assertThat(NAITE.diff(many, Map.of()))
                .hasToString("BundleDiff[changes=15 [k10, k11, k12, k13, k14, k15, k16, k17, k18, k19, ...]]");
    }

    @Test
    void doesNotChangeWithTheMapItWasMadeFrom() {
        SortedMap<String, DocumentChange> changes = new TreeMap<>(Map.of("a", new Added("1")));
        BundleDiff diff = new BundleDiff(changes);
        changes.clear();

        assertThat(diff.changes()).containsOnlyKeys("a");
        assertThatExceptionOfType(UnsupportedOperationException.class).isThrownBy(() -> diff.changes().clear());
    }

    @Test
    void doesNotChangeWithTheListsItWasMadeFrom() {
        List<String> lines = new ArrayList<>(List.of("a\n"));
        LineChange change = new LineChange(LineChange.Type.REPLACE, 1, lines, 1, lines);
        lines.clear();

        assertThat(change.before()).containsExactly("a\n");
        assertThat(change.after()).containsExactly("a\n");
    }

    @Test
    void refusesNullWhereItIsMade() {
        SortedMap<String, DocumentChange> withNull = new TreeMap<>();
        withNull.put("a", null);
        SortedMap<String, DocumentChange> withNullKey = new TreeMap<>(Comparator.nullsFirst(Comparator.naturalOrder()));
        withNullKey.put(null, new Added(""));
        Instant now = Instant.EPOCH;
        Optional<String> none = Optional.empty();
        List<ThrowingCallable> calls = List.of(
                () -> new BundleDiff(null),
                () -> new BundleDiff(withNull),
                () -> new BundleDiff(withNullKey),
                () -> new Snapshot(1, null, none, none, Map.of()),
                () -> new Snapshot(1, now, null, none, Map.of()),
                () -> new Snapshot(1, now, none, null, Map.of()),
                () -> new Snapshot(1, now, none, none, null),
                () -> new Added(null),
                () -> new Removed(null),
                () -> new Modified(null, ""),
                () -> new Modified("", null),
                () -> new LineChange(null, 1, List.of(), 1, List.of()),
                () -> new LineChange(LineChange.Type.INSERT, 1, null, 1, List.of()),
                () -> new LineChange(LineChange.Type.INSERT, 1, List.of(), 1, null));
        assertThat(calls).allSatisfy(call -> assertThatNullPointerException().isThrownBy(call));
    }

    @Test
    void everythingIsNewComparedWithNothing() {
        assertThat(NAITE.diff(Map.of(), Map.of("a", "1")).changes())
                .containsExactly(Map.entry("a", new Added("1")));
        assertThat(NAITE.diff(Map.of(), Map.of()).changes()).isEmpty();
    }

    @Test
    void agreesWithTheDifferenceBetweenTheVersionsThatAreSavedLater() {
        Random random = new Random(3);
        Naite naite = Naite.inMemory().build();
        for (int round = 0; round < 200; round++) {
            Map<String, String> before = randomDocuments(random);
            Map<String, String> after = randomDocuments(random);
            BundleDiff preview = NAITE.diff(before, after);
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
        BundleDiff diff = NAITE.diff(Map.of("a", "1"), after);
        after.put("a", "3");

        assertThat(diff.changes()).containsExactly(Map.entry("a", new Modified("1", "2")));
    }

    @Test
    void refusesNull() {
        Map<String, String> nothing = Map.of();
        Map<String, String> nullText = Collections.singletonMap("a", null);
        Map<String, String> nullKey = Collections.singletonMap(null, "text");

        assertThatIllegalArgumentException().isThrownBy(() -> NAITE.diff(null, nothing));
        assertThatIllegalArgumentException().isThrownBy(() -> NAITE.diff(nothing, null));
        assertThatIllegalArgumentException().isThrownBy(() -> NAITE.diff(nullText, nothing));
        assertThatIllegalArgumentException().isThrownBy(() -> NAITE.diff(Map.of("a", "1"), nullText));
        assertThatIllegalArgumentException().isThrownBy(() -> NAITE.diff(nullKey, nothing));
        assertThatIllegalArgumentException().isThrownBy(() -> NAITE.diff(nothing, nullKey));
    }

    @Test
    void tellsKeysApartEvenIfTheMapsDoNot() {
        Map<String, String> before = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        before.put("A", "same");
        Map<String, String> after = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        after.put("a", "same");

        assertThat(NAITE.diff(before, after).changes())
                .containsExactly(Map.entry("A", new Removed("same")), Map.entry("a", new Added("same")));
        assertThat(NAITE.diff(Map.of("A", "same"), after))
                .isEqualTo(NAITE.diff(before, Map.of("a", "same")));
    }

    @Test
    void refusesKeysThatCannotBeSaved() {
        for (String key : new String[] {"", "a\0", "\uD800", "k".repeat(1025)}) {
            Map<String, String> documents = Map.of("?", "a", key, "b");
            assertThatIllegalArgumentException().isThrownBy(() -> NAITE.diff(Map.of(), documents));
            assertThatIllegalArgumentException().isThrownBy(() -> NAITE.diff(documents, Map.of()));
        }
    }

    @Test
    void refusesWhatSavingRefuses() {
        Naite naite = Naite.inMemory().maxDocumentBytes(10).maxBundleBytes(25).build();
        Map<String, String> before = Map.of("a", "0123456789", "b", "0123456789");
        naite.save("b", 0, before);

        assertAccepts(naite, before, Map.of("a", "0123456789", "b", "9876543210", "c", "01234"));
        assertRefuses(naite, before, Map.of("a", "0123456789", "b", "0123456789", "c", "012345"));
        assertRefuses(naite, before, Map.of("a", "01234567890"));
        assertRefuses(naite, before, Map.of("a", "가나다라")); // 12 bytes
        assertRefuses(naite, before, Map.of("a", "\uD800"));
    }

    private static void assertAccepts(Naite naite, Map<String, String> before, Map<String, String> after) {
        assertThat(naite.diff(before, after).changes()).isNotEmpty();
        assertThat(naite.save("b", 1, after)).isEqualTo(2);
        naite.save("b", 2, before);
        assertThat(naite.versions("b")).hasSize(3);
    }

    private static void assertRefuses(Naite naite, Map<String, String> before, Map<String, String> after) {
        assertThatIllegalArgumentException().isThrownBy(() -> naite.diff(before, after));
        assertThatIllegalArgumentException().isThrownBy(() -> naite.save("b", 3, after));
    }

    @Test
    void refusesHugeTextsWithoutAnySetting() {
        Map<String, String> huge = Map.of("a", "a".repeat(16 * 1024 * 1024 + 1));

        assertThatIllegalArgumentException().isThrownBy(() -> NAITE.diff(Map.of(), huge));
        assertThatIllegalArgumentException().isThrownBy(() -> NAITE.diff(huge, Map.of()));
    }

    @Test
    void refusesTooManyDocumentsWithoutEncodingThemAll() {
        String text = "a".repeat(16 * 1024 * 1024);
        Map<String, String> huge = new HashMap<>(); // 16 GB, but the text is in memory only once.
        for (int i = 0; i < 1000; i++) {
            huge.put("d" + i, text);
        }

        assertThatIllegalArgumentException().isThrownBy(() -> NAITE.diff(Map.of(), huge));
        assertThatIllegalArgumentException().isThrownBy(() -> NAITE.save("huge", 0, huge));
    }

    @Test
    void readsNoFurtherThanTheFirstTextThatItRefuses() {
        Map<String, String> endless = new AbstractMap<>() {
            @Override
            public Set<Entry<String, String>> entrySet() {
                return new AbstractSet<>() {
                    @Override
                    public Iterator<Entry<String, String>> iterator() {
                        return Stream.iterate(0, i -> i + 1)
                                .map(i -> {
                                    assertThat(i).isZero();
                                    return Map.entry("d" + i, "\uD800");
                                })
                                .iterator();
                    }

                    @Override
                    public int size() {
                        return 1; // A copy made from it would not allocate for more.
                    }
                };
            }
        };

        assertThatIllegalArgumentException().isThrownBy(() -> NAITE.diff(Map.of(), endless));
        assertThatIllegalArgumentException().isThrownBy(() -> NAITE.save("endless", 0, endless));
    }

    @Test
    void countsDocumentsWithEqualKeysOnce() {
        String text = "a".repeat(16 * 1024 * 1024);
        Map<String, String> state = new IdentityHashMap<>();
        for (int i = 0; i < 5; i++) {
            state.put(new String("a"), text);
        }

        assertThat(NAITE.diff(Map.of(), state).changes()).containsOnlyKeys("a");
        assertThat(NAITE.save("equal-keys", 0, state)).isEqualTo(1);
    }

    @Test
    void comparesTheTextsThatItHasChecked() {
        Naite naite = Naite.inMemory().maxDocumentBytes(1).build();
        Map<String, String> changing = new AbstractMap<>() {
            private String text = "";

            @Override
            public int size() {
                return 1;
            }

            @Override
            public Set<Entry<String, String>> entrySet() {
                text += "x"; // As if another thread wrote between two reads.
                return Map.of("a", text).entrySet();
            }
        };

        assertThat(naite.diff(Map.of(), changing).changes()).containsExactly(Map.entry("a", new Added("x")));
    }

    @Test
    void refusesToReadABundleThatNoVersionCanHold() {
        String text = "a".repeat(13 * 1024 * 1024);
        Map<String, String> huge = Map.of("a", text, "b", text, "c", text, "d", text, "e", text);

        assertThatIllegalArgumentException().isThrownBy(() -> NAITE.diff(huge, Map.of()));
    }
}
