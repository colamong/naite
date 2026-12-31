package io.github.colamong.naite;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.NavigableMap;
import java.util.Optional;
import java.util.Random;
import java.util.TreeMap;
import java.util.UUID;
import java.util.stream.LongStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/** What every storage must do. */
public abstract class StorageContract {

    private static final Instant START = Instant.parse("2027-01-01T00:00:00.123456Z");
    private static final int MIB = 1024 * 1024;

    protected final MutableClock clock = new MutableClock(START);
    protected final String bundle = "bundle-" + UUID.randomUUID();

    protected abstract Naite.Builder newNaite();

    private Naite naite() {
        return newNaite().clock(clock).build();
    }

    /** Saves versions 1 to {@code count}, one minute apart, where document "n" holds the version number. */
    private Naite withVersions(int count) {
        Naite naite = naite();
        saveVersions(naite, 0, count);
        return naite;
    }

    private void saveVersions(Naite naite, long from, int count) {
        for (long version = from; version < from + count; version++) {
            clock.advance(Duration.ofMinutes(1));
            naite.save(bundle, version, Map.of("n", String.valueOf(version + 1), "same", "그대로"));
        }
    }

    private static LongStream numbers(Naite naite, String bundle) {
        return naite.versions(bundle).stream().mapToLong(VersionInfo::version);
    }

    @Test
    void readsEveryVersionOfFullSaves() {
        Naite naite = naite();
        assertThat(naite.save(bundle, 0, Map.of("a.md", "처음", "b.md", "그대로"))).isEqualTo(1);
        assertThat(naite.save(bundle, 1, Map.of("a.md", "수정", "c.md", "추가"))).isEqualTo(2);

        assertThat(naite.read(bundle, 1).documents()).isEqualTo(Map.of("a.md", "처음", "b.md", "그대로"));
        assertThat(naite.read(bundle, 2).documents()).isEqualTo(Map.of("a.md", "수정", "c.md", "추가"));
    }

    @Test
    void readsEveryVersionOfChanges() {
        Naite naite = naite();
        naite.save(bundle, 0, Changes.builder().put("a", "1").put("b", "1").build());
        naite.save(bundle, 1, Changes.builder().put("a", "2").remove("b").build());

        assertThat(naite.read(bundle, 1).documents()).isEqualTo(Map.of("a", "1", "b", "1"));
        assertThat(naite.read(bundle, 2).documents()).isEqualTo(Map.of("a", "2"));
    }

    @Test
    void savesDocumentsThatSwapTheirContent() {
        Naite naite = naite();
        naite.save(bundle, 0, Map.of("a", "one", "b", "two"));
        naite.save(bundle, 1, Map.of("a", "two", "b", "one"));
        naite.save(bundle, 2, Changes.builder().put("a", "one").put("b", "two").build());

        assertThat(naite.read(bundle, 1).documents()).isEqualTo(Map.of("a", "one", "b", "two"));
        assertThat(naite.read(bundle, 2).documents()).isEqualTo(Map.of("a", "two", "b", "one"));
        assertThat(naite.read(bundle, 3).documents()).isEqualTo(Map.of("a", "one", "b", "two"));
    }

    @Test
    void savesABundleOfManyDocuments() {
        Naite naite = naite();
        Map<String, String> first = new HashMap<>();
        for (int i = 0; i < 1000; i++) {
            first.put("doc-" + i, "text " + i);
        }
        Map<String, String> second = new HashMap<>(first);
        second.put("doc-1", "changed");
        second.remove("doc-2");
        second.put("new", "added");
        naite.save(bundle, 0, first);
        naite.save(bundle, 1, second);
        naite.save(bundle, 2, first);

        assertThat(naite.read(bundle, 1).documents()).isEqualTo(first);
        assertThat(naite.read(bundle, 2).documents()).isEqualTo(second);
        assertThat(naite.read(bundle, 3).documents()).isEqualTo(first);
    }

    @Test
    void savingTheSameStateStillMakesAVersion() {
        Naite naite = naite();
        naite.save(bundle, 0, Map.of("a", "1"));

        assertThat(naite.save(bundle, 1, Map.of("a", "1"))).isEqualTo(2);
        assertThat(naite.save(bundle, 2, Changes.builder().build())).isEqualTo(3);
        assertThat(naite.read(bundle, 1).documents()).isEqualTo(Map.of("a", "1"));
    }

    @Test
    void refusesToOverwriteANewerVersion() {
        Naite naite = withVersions(2);

        assertThatExceptionOfType(VersionConflictException.class)
                .isThrownBy(() -> naite.save(bundle, 1, Map.of("n", "lost")))
                .satisfies(e -> {
                    assertThat(e.expectedVersion()).isEqualTo(1);
                    assertThat(e.actualVersion()).hasValue(2);
                });
        assertThatExceptionOfType(VersionConflictException.class)
                .isThrownBy(() -> naite.save(bundle, 0, Map.of("n", "lost")));
        assertThat(naite.latest(bundle).orElseThrow().documents()).containsEntry("n", "2");
    }

    @Test
    void refusesToContinueABundleThatDoesNotExist() {
        assertThatExceptionOfType(VersionConflictException.class)
                .isThrownBy(() -> naite().save(bundle, 3, Map.of("a", "1")))
                .satisfies(e -> assertThat(e.actualVersion()).hasValue(0));
        assertThat(naite().latest(bundle)).isEmpty();
        assertThat(naite().versions(bundle)).isEmpty();
        assertThat(naite().prune(bundle, Retention.maxVersions(1))).isZero();
        assertThatExceptionOfType(VersionNotFoundException.class).isThrownBy(() -> naite().read(bundle, 1));
    }

    @Test
    void reportsVersionsThatDoNotExistYet() {
        Naite naite = withVersions(1);
        for (long version : new long[] {-1, 0, 2}) {
            assertThatExceptionOfType(VersionNotFoundException.class).isThrownBy(() -> naite.read(bundle, version));
        }
    }

    @Test
    void keepsHistoryOfAKeyThatWasRemovedAndAddedAgain() {
        Naite naite = naite();
        naite.save(bundle, 0, Map.of("a", "first"));
        naite.save(bundle, 1, Map.of());
        naite.save(bundle, 2, Map.of("a", "second"));
        naite.save(bundle, 3, Map.of("a", "third"));

        assertThat(naite.read(bundle, 1).documents()).isEqualTo(Map.of("a", "first"));
        assertThat(naite.read(bundle, 2).documents()).isEmpty();
        assertThat(naite.read(bundle, 3).documents()).isEqualTo(Map.of("a", "second"));
        assertThat(naite.read(bundle, 4).documents()).isEqualTo(Map.of("a", "third"));
    }

    @Test
    void refusesToRemoveAMissingDocument() {
        Naite naite = withVersions(1);
        assertThatIllegalArgumentException()
                .isThrownBy(() -> naite.save(bundle, 1, Changes.builder().remove("missing").build()));
        assertThat(numbers(naite, bundle)).containsExactly(1L);
    }

    @Test
    void remembersWhoWhenAndWhy() {
        Naite naite = naite();
        naite.save(bundle, 0, Map.of("a", "1"), Commit.by("민석").message("첫 저장"));
        clock.advance(Duration.ofSeconds(5));
        naite.save(bundle, 1, Changes.builder().put("a", "2").build());

        VersionInfo first = new VersionInfo(1, START, Optional.of("민석"), Optional.of("첫 저장"));
        VersionInfo second = new VersionInfo(2, START.plusSeconds(5), Optional.empty(), Optional.empty());
        assertThat(naite.versions(bundle)).containsExactly(second, first);
        assertThat(naite.read(bundle, 1))
                .isEqualTo(new Snapshot(1, START, first.author(), first.message(), Map.of("a", "1")));
        assertThat(naite.latest(bundle))
                .contains(new Snapshot(2, second.createdAt(), second.author(), second.message(), Map.of("a", "2")));
    }

    @Test
    void listsVersionsInPages() {
        Naite naite = withVersions(5);

        assertThat(naite.versions(bundle, 5, 2)).extracting(VersionInfo::version).containsExactly(5L, 4L);
        assertThat(naite.versions(bundle, 3, 2)).extracting(VersionInfo::version).containsExactly(3L, 2L);
        assertThat(naite.versions(bundle, 1, 2)).extracting(VersionInfo::version).containsExactly(1L);
        assertThat(naite.versions(bundle, 0, 2)).isEmpty();
        assertThatIllegalArgumentException().isThrownBy(() -> naite.versions(bundle, 5, 0));
    }

    @Test
    void keepsTheLastVersions() {
        Naite naite = withVersions(10);

        assertThat(naite.prune(bundle, Retention.maxVersions(3))).isEqualTo(7);

        assertThat(numbers(naite, bundle)).containsExactly(10L, 9L, 8L);
        for (long version = 8; version <= 10; version++) {
            assertThat(naite.read(bundle, version).documents()).containsEntry("n", String.valueOf(version));
        }
        assertThatExceptionOfType(VersionNotFoundException.class).isThrownBy(() -> naite.read(bundle, 7));
        assertThat(naite.prune(bundle, Retention.maxVersions(3))).isZero();
    }

    @Test
    void removesOldVersionsButNeverTheLatest() {
        Naite naite = withVersions(5); // saved 4, 3, 2, 1 and 0 minutes ago

        // Version 2 was replaced exactly 2 minutes ago.
        assertThat(naite.prune(bundle, Retention.maxAge(Duration.ofMinutes(2)))).isEqualTo(1);
        assertThat(numbers(naite, bundle)).containsExactly(5L, 4L, 3L, 2L);

        clock.advance(Duration.ofDays(365));
        assertThat(naite.prune(bundle, Retention.maxAge(Duration.ofMinutes(2)))).isEqualTo(3);
        assertThat(numbers(naite, bundle)).containsExactly(5L);
        assertThat(naite.latest(bundle).orElseThrow().documents()).containsEntry("n", "5");
    }

    @Test
    void removesVersionsThatBreakEitherLimit() {
        Naite naite = withVersions(5);
        assertThat(naite.prune(bundle, Retention.maxVersions(4).andMaxAge(Duration.ofMinutes(1)))).isEqualTo(2);
        assertThat(numbers(naite, bundle)).containsExactly(5L, 4L, 3L);
        assertThat(naite.prune(bundle, Retention.maxVersions(2).andMaxAge(Duration.ofMinutes(1)))).isEqualTo(1);
        assertThat(numbers(naite, bundle)).containsExactly(5L, 4L);
    }

    /** Versions 1 to 12 are a year old, and version 13 was saved today. */
    @ParameterizedTest
    @CsvSource(nullValues = "-", value = {
        "-, 90, -, 12",
        "-, 90, 10, 4",
        "-, 90, 1, 12",
        "-, 90, 13, 1",
        "-, 90, 2147483647, 1",
        "5, 90, -, 12",
        "5, 90, 3, 11",
        "5, 90, 5, 9",
        "5, -, 3, 9",
        "-, 1000, 3, 1",
    })
    void keepsAMinimumOfVersionsHoweverOldTheyAre(Integer max, Integer days, Integer min, long oldest) {
        withVersions(12);
        clock.advance(Duration.ofDays(365));
        Retention retention = max == null ? Retention.maxAge(Duration.ofDays(days)) : Retention.maxVersions(max);
        if (max != null && days != null) {
            retention = retention.andMaxAge(Duration.ofDays(days));
        }
        if (min != null) {
            retention = retention.andMinVersions(min);
        }

        saveVersions(newNaite().clock(clock).retention(retention).build(), 12, 1);

        assertThat(numbers(naite(), bundle).boxed()).hasSize(Math.toIntExact(13 - oldest + 1)).last().isEqualTo(oldest);
        assertThat(naite().read(bundle, oldest).documents()).containsEntry("n", String.valueOf(oldest));
        assertThat(naite().prune(bundle, retention)).isZero();
    }

    @Test
    void keepsTheVersionThatASaveReplacesHoweverOldItIs() {
        Naite naite = newNaite().clock(clock).retention(Retention.maxAge(Duration.ofDays(90))).build();
        saveVersions(naite, 0, 2);
        clock.advance(Duration.ofDays(200));
        saveVersions(naite, 2, 1);

        assertThat(numbers(naite, bundle)).containsExactly(3L, 2L);
        assertThat(naite.restore(bundle, 2, 3)).isEqualTo(4);

        clock.advance(Duration.ofDays(91));
        saveVersions(naite, 4, 1);
        assertThat(numbers(naite, bundle)).containsExactly(5L, 4L);
    }

    @ParameterizedTest
    @ValueSource(longs = {1, 2, 3, 4, 5, 6, 7, 8, 9, 10})
    void keepsEveryVersionThatWasTheLatestWithinTheAge(long seed) {
        Random random = new Random(seed);
        NavigableMap<Long, Instant> savedAt = new TreeMap<>();
        for (int i = 0; i < 40; i++) {
            clock.advance(Duration.ofNanos(random.nextInt(4000))); // Times are stored in microseconds.
            int count = 1 + random.nextInt(20);
            Duration age = Duration.ofNanos(1 + random.nextInt(40_000));
            int min = 1 + random.nextInt(count);
            Retention retention = Retention.maxVersions(count).andMaxAge(age).andMinVersions(min);
            Naite pruning = newNaite().clock(clock).retention(retention).build();
            Map<String, String> state = Map.of("n", String.valueOf(i));
            int way = i == 0 ? 0 : random.nextInt(3);

            long latest = way == 1 ? pruning.repair(bundle, i, state, Commit.none())
                    : way == 2 ? naite().save(bundle, i, state)
                    : pruning.save(bundle, i, state);
            savedAt.put(latest, clock.instant().truncatedTo(ChronoUnit.MICROS));
            if (way == 2) {
                clock.advance(Duration.ofNanos(random.nextInt(4000)));
                naite().prune(bundle, retention);
            }

            Instant start = clock.instant().truncatedTo(ChronoUnit.MICROS).minus(age);
            savedAt.keySet().removeIf(version -> version <= latest - count
                    || version <= latest - min && savedAt.get(version + 1).isBefore(start));
            assertThat(numbers(naite(), bundle)).containsExactlyElementsOf(savedAt.descendingKeySet());
        }
    }

    @Test
    void keepsTheVersionThatASaveReplacesForTheShortestAge() {
        withVersions(1);
        Naite naite = newNaite().clock(clock).retention(Retention.maxAge(Duration.ofNanos(1))).build();

        clock.advance(Duration.ofSeconds(1).plusNanos(900));
        naite.save(bundle, 1, Map.of("n", "2"));
        assertThat(numbers(naite, bundle)).containsExactly(2L, 1L);

        clock.advance(Duration.ofSeconds(1));
        naite.repair(bundle, 2, Map.of("n", "3"), Commit.none());
        assertThat(numbers(naite, bundle)).containsExactly(3L, 2L);
    }

    @Test
    void acceptsAnAgeLongerThanTime() {
        Naite naite = withVersions(2);
        assertThat(naite.prune(bundle, Retention.maxAge(Duration.ofSeconds(Long.MAX_VALUE)))).isZero();
    }

    /** The clock may be wrong, but both storages have to do the same then. */
    @ParameterizedTest
    @CsvSource({
        "-1000000000-01-01T00:00:00Z, 0", // Instant.MIN
        "-10000-01-01T00:00:00Z, 0",
        "+500000-01-01T00:00:00Z, 2",
        "+1000000000-12-31T23:59:59Z, 2", // The last second of Instant.MAX.
    })
    void prunesAtTheEdgesOfTime(Instant now, int removed) {
        withVersions(3);
        Naite naite = newNaite().clock(Clock.fixed(now, ZoneOffset.UTC)).build();

        assertThat(naite.prune(bundle, Retention.maxAge(Duration.ofDays(1)))).isEqualTo(removed);
    }

    @Test
    void countsWithoutLookingAtTheTime() {
        Clock antiquity = Clock.fixed(Instant.parse("-0043-03-15T12:00:00Z"), ZoneOffset.UTC);
        Naite naite = newNaite().clock(antiquity).build();
        naite.save(bundle, 0, Map.of("a", "1"));
        naite.save(bundle, 1, Map.of("a", "2"));

        assertThat(naite.prune(bundle, Retention.maxVersions(2))).isZero();
        assertThat(naite.read(bundle, 1).createdAt()).isEqualTo(antiquity.instant());
    }

    @Test
    void prunesWhileSavingWhenAskedTo() {
        Naite naite = newNaite().clock(clock).retention(Retention.maxVersions(3)).build();
        saveVersions(naite, 0, 10);

        assertThat(numbers(naite, bundle)).containsExactly(10L, 9L, 8L);
        assertThat(naite.read(bundle, 8).documents()).containsEntry("n", "8");
    }

    /** The database keeps microseconds. A time that changes after a save would not match what the caller remembers. */
    @Test
    void keepsTimesInMicroseconds() {
        Clock nanoseconds = Clock.fixed(Instant.parse("2026-01-01T00:00:00.123456789Z"), ZoneOffset.UTC);
        Naite naite = newNaite().clock(nanoseconds).build();
        naite.save(bundle, 0, Map.of("a", "1"));
        naite.save(bundle, 1, Map.of("a", "2"));

        Instant kept = Instant.parse("2026-01-01T00:00:00.123456Z");
        assertThat(naite.read(bundle, 1).createdAt()).isEqualTo(kept);
        assertThat(naite.latest(bundle).orElseThrow().createdAt()).isEqualTo(kept);
        assertThat(naite.versions(bundle)).extracting(VersionInfo::createdAt).containsExactly(kept, kept);
    }

    @Test
    void timeNeverGoesBackwards() {
        Naite naite = withVersions(2);
        Instant second = clock.instant();
        clock.advance(Duration.ofDays(-1));
        naite.save(bundle, 2, Map.of());

        assertThat(naite.latest(bundle).orElseThrow().createdAt()).isEqualTo(second);
    }

    @Test
    void measuresTheAgeFromNowAndNotFromTheLatestVersion() {
        Naite naite = withVersions(1);
        clock.advance(Duration.ofSeconds(1));
        naite.save(bundle, 1, Map.of());
        clock.advance(Duration.ofSeconds(9));
        naite.save(bundle, 2, Map.of());
        clock.advance(Duration.ofSeconds(-8));

        assertThat(naite.prune(bundle, Retention.maxAge(Duration.ofSeconds(2)))).isZero();
    }

    @Test
    void countLimitStillWorksAfterAClockThatRanAhead() {
        Naite naite = withVersions(1);
        clock.advance(Duration.ofDays(365));
        naite.save(bundle, 1, Map.of());
        clock.advance(Duration.ofDays(-365));
        saveVersions(naite, 2, 3);

        assertThat(naite.prune(bundle, Retention.maxVersions(2))).isEqualTo(3);
        assertThat(numbers(naite, bundle)).containsExactly(5L, 4L);
    }

    @Test
    void importsOldCopiesThroughAnOldClock() {
        clock.advance(Duration.ofDays(-30));
        Instant firstImported = clock.instant().plus(Duration.ofMinutes(1));
        saveVersions(naite(), 0, 5);
        clock.advance(Duration.ofDays(30));
        Naite naite = naite();
        naite.save(bundle, 5, Map.of("n", "now"));

        assertThat(numbers(naite, bundle)).containsExactly(6L, 5L, 4L, 3L, 2L, 1L);
        assertThat(naite.read(bundle, 1).createdAt()).isEqualTo(firstImported);
        // Version 5 was the latest until a moment ago.
        assertThat(naite.prune(bundle, Retention.maxAge(Duration.ofDays(1)))).isEqualTo(4);
    }

    @Test
    void erasesContentWithoutReusingVersionNumbers() {
        Naite naite = withVersions(5);
        naite.save(bundle, 5, Map.of());
        naite.prune(bundle, Retention.maxVersions(1));

        assertThat(naite.latest(bundle).orElseThrow().documents()).isEmpty();
        assertThat(numbers(naite, bundle)).containsExactly(6L);
        assertThat(naite.save(bundle, 6, Map.of("a", "again"))).isEqualTo(7);
        assertThat(naite.read(bundle, 6).documents()).isEmpty();
    }

    @Test
    void comparesTwoVersions() {
        Naite naite = naite();
        naite.save(bundle, 0, Map.of("removed", "r", "modified", "1\n2\n", "same", "s"));
        naite.save(bundle, 1, Map.of("added", "a", "modified", "1\ntwo\n", "same", "s"));

        assertThat(naite.diff(bundle, 1, 2).changes())
                .containsExactly(
                        Map.entry("added", new DocumentChange.Added("a")),
                        Map.entry("modified", new DocumentChange.Modified("1\n2\n", "1\ntwo\n")),
                        Map.entry("removed", new DocumentChange.Removed("r")));
        assertThat(naite.diff(bundle, 2, 1).changes()).containsEntry("removed", new DocumentChange.Added("r"));
        assertThat(naite.diff(bundle, 2, 2).changes()).isEmpty();
        assertThatExceptionOfType(VersionNotFoundException.class).isThrownBy(() -> naite.diff(bundle, 1, 3));
    }

    @Test
    void restoresAnOldVersionAsANewOne() {
        Naite naite = withVersions(5);

        assertThatExceptionOfType(VersionConflictException.class).isThrownBy(() -> naite.restore(bundle, 1, 4));
        assertThat(naite.restore(bundle, 1, 5, Commit.by("민석"))).isEqualTo(6);

        assertThat(naite.read(bundle, 6).documents()).isEqualTo(naite.read(bundle, 1).documents());
        assertThat(naite.latest(bundle).orElseThrow().author()).contains("민석");
        assertThat(naite.read(bundle, 5).documents()).containsEntry("n", "5");
        assertThat(naite.restore(bundle, 5, 6)).isEqualTo(7);
        assertThatExceptionOfType(VersionNotFoundException.class).isThrownBy(() -> naite.restore(bundle, 99, 7));
    }

    @Test
    void listsBundlesByName() {
        Naite naite = naite();
        for (String suffix : new String[] {"c", "a", "b"}) {
            naite.save(bundle + suffix, 0, Map.of());
        }

        // Other tests share the storage, so only what follows the name of this test is known.
        assertThat(naite.bundles(bundle, 2)).containsExactly(bundle + "a", bundle + "b");
        assertThat(naite.bundles(bundle + "b", 1)).containsExactly(bundle + "c");
        assertThat(naite.bundles()).contains(bundle + "a", bundle + "b", bundle + "c").doesNotContain(bundle);
        assertThatIllegalArgumentException().isThrownBy(() -> naite.bundles(bundle, 0));
        assertThatIllegalArgumentException().isThrownBy(() -> naite.bundles(null, 1));
    }

    @Test
    void repairsWithoutLosingAnything() {
        Naite naite = withVersions(5);

        assertThatExceptionOfType(VersionConflictException.class)
                .isThrownBy(() -> naite.repair(bundle, 4, Map.of("n", "lost"), Commit.none()));
        assertThatIllegalArgumentException()
                .isThrownBy(() -> naite.repair(bundle, 0, Map.of("n", "0"), Commit.none()));
        assertThatIllegalArgumentException().isThrownBy(() -> naite.repair(bundle, 5, null, Commit.none()));
        assertThat(naite.repair(bundle, 5, Map.of("n", "6", "new", "추가"), Commit.by("민석"))).isEqualTo(6);
        saveVersions(naite, 6, 3);

        assertThat(numbers(naite, bundle)).containsExactly(9L, 8L, 7L, 6L, 5L, 4L, 3L, 2L, 1L);
        assertThat(naite.read(bundle, 6).documents()).isEqualTo(Map.of("n", "6", "new", "추가"));
        assertThat(naite.read(bundle, 6).author()).contains("민석");
        for (long version : new long[] {1, 2, 3, 4, 5, 7, 8, 9}) {
            assertThat(naite.read(bundle, version).documents())
                    .isEqualTo(Map.of("n", String.valueOf(version), "same", "그대로"));
        }
    }

    @Test
    void repairPrunesAndLimitsLikeASave() {
        withVersions(5);
        Naite pruning = newNaite().clock(clock).retention(Retention.maxVersions(2)).build();
        String quarter = "a".repeat(16 * MIB);

        assertThatIllegalArgumentException().isThrownBy(() -> pruning.repair(
                bundle, 5, Map.of("1", quarter, "2", quarter, "3", quarter, "4", quarter, "5", "a"), Commit.none()));
        pruning.repair(bundle, 5, Map.of("n", "6"), Commit.none());

        assertThat(numbers(pruning, bundle)).containsExactly(6L, 5L);
    }

    private static List<Long> changes(Naite naite, String bundle, String key) {
        return naite.versions(bundle, key).stream().map(VersionInfo::version).toList();
    }

    /** The lines without their line breaks, each after the version that wrote it, or after "?". */
    private static List<String> blame(Naite naite, String bundle, String key, long version) {
        return naite.blame(bundle, key, version).stream()
                .map(line -> line.changedIn().map(info -> String.valueOf(info.version())).orElse("?") + " "
                        + line.text().strip())
                .toList();
    }

    @Test
    void listsTheVersionsThatChangedOneDocument() {
        Naite naite = naite();
        naite.save(bundle, 0, Map.of("other", "1"), Commit.by("a"));
        naite.save(bundle, 1, Map.of("other", "1", "doc", "one"), Commit.by("b").message("added"));
        naite.save(bundle, 2, Map.of("other", "2", "doc", "one"));
        naite.save(bundle, 3, Map.of("other", "2", "doc", "two"));
        naite.save(bundle, 4, Map.of("other", "2"));
        naite.save(bundle, 5, Map.of("other", "3"));
        naite.save(bundle, 6, Map.of("other", "3", "doc", "two"));

        assertThat(changes(naite, bundle, "doc")).containsExactly(7L, 5L, 4L, 2L);
        assertThat(changes(naite, bundle, "other")).containsExactly(6L, 3L, 1L);
        assertThat(naite.versions(bundle, "doc").getLast())
                .isEqualTo(new VersionInfo(2, START, Optional.of("b"), Optional.of("added")));
        assertThat(naite.versions(bundle, "missing")).isEmpty();
        assertThat(naite.versions(bundle + "?", "doc")).isEmpty();
    }

    @Test
    void listsTheVersionsOfOneDocumentInPages() {
        Naite naite = naite();
        for (int i = 0; i < 9; i++) {
            naite.save(bundle, i, Map.of("odd", String.valueOf(i / 2), "all", String.valueOf(i)));
        }

        assertThat(naite.versions(bundle, "odd", 9, 2)).extracting(VersionInfo::version).containsExactly(9L, 7L);
        assertThat(naite.versions(bundle, "odd", 6, 2)).extracting(VersionInfo::version).containsExactly(5L, 3L);
        assertThat(naite.versions(bundle, "odd", 2, 2)).extracting(VersionInfo::version).containsExactly(1L);
        assertThat(naite.versions(bundle, "odd", 100, 1)).extracting(VersionInfo::version).containsExactly(9L);
        assertThat(naite.versions(bundle, "odd", 0, 2)).isEmpty();
        assertThat(naite.versions(bundle, "odd", -1, 2)).isEmpty();
    }

    @Test
    void tellsWhoWroteEachLine() {
        Naite naite = naite();
        naite.save(bundle, 0, Map.of("doc", "title\nold\nend"), Commit.by("first"));
        naite.save(bundle, 1, Map.of("doc", "title\nnew\nend"), Commit.by("second"));
        naite.save(bundle, 2, Map.of("doc", "title\nnew\nmore\nend\n"), Commit.by("third"));

        VersionInfo first = new VersionInfo(1, START, Optional.of("first"), Optional.empty());
        VersionInfo second = new VersionInfo(2, START, Optional.of("second"), Optional.empty());
        VersionInfo third = new VersionInfo(3, START, Optional.of("third"), Optional.empty());
        assertThat(naite.blame(bundle, "doc", 3))
                .containsExactly(
                        new BlamedLine("title\n", Optional.of(first)),
                        new BlamedLine("new\n", Optional.of(second)),
                        new BlamedLine("more\n", Optional.of(third)),
                        new BlamedLine("end\n", Optional.of(third))); // The line break is new.
        assertThat(blame(naite, bundle, "doc", 2)).containsExactly("1 title", "2 new", "1 end");
        assertThat(blame(naite, bundle, "doc", 1)).containsExactly("1 title", "1 old", "1 end");
    }

    @Test
    void creditsRestoredAndRecreatedLinesToTheVersionThatBroughtThemBack() {
        Naite naite = naite();
        naite.save(bundle, 0, Map.of("doc", "a\nb\n"));
        naite.save(bundle, 1, Map.of("doc", "a\nc\n"));
        naite.restore(bundle, 1, 2);
        assertThat(blame(naite, bundle, "doc", 3)).containsExactly("1 a", "3 b");

        naite.save(bundle, 3, Map.of());
        naite.save(bundle, 4, Map.of("doc", "a\nb\n"));
        assertThat(blame(naite, bundle, "doc", 5)).containsExactly("5 a", "5 b");
        assertThat(changes(naite, bundle, "doc")).containsExactly(5L, 4L, 3L, 2L, 1L);
    }

    @Test
    void admitsWhatRetentionHasForgotten() {
        Naite naite = naite();
        naite.save(bundle, 0, Map.of("doc", "a\nb\n"));
        naite.save(bundle, 1, Map.of("doc", "a\nB\n"));
        naite.save(bundle, 2, Map.of("doc", "a\nB\nc\n"));
        naite.prune(bundle, Retention.maxVersions(2));

        assertThat(changes(naite, bundle, "doc")).containsExactly(3L);
        assertThat(blame(naite, bundle, "doc", 3)).containsExactly("? a", "? B", "3 c");
        assertThat(blame(naite, bundle, "doc", 2)).containsExactly("? a", "? B");
        assertThat(naite.versions(bundle, "doc", 2, 5)).isEmpty();
        assertThat(naite.versions(bundle, "doc", 1, 5)).isEmpty();
        assertThatExceptionOfType(VersionNotFoundException.class).isThrownBy(() -> naite.blame(bundle, "doc", 1));
    }

    @Test
    void followsADocumentAcrossManyKeyframesAndARepair() {
        Naite naite = naite();
        String text = "";
        for (int i = 1; i <= 300; i++) {
            text += "line " + i + "\n";
            naite.save(bundle, i - 1, Map.of("doc", text, "same", "그대로"));
        }
        naite.repair(bundle, 300, Map.of("same", "그대로", "doc", text + "line 301\n"), Commit.none());

        List<Long> all = LongStream.rangeClosed(1, 301).map(i -> 302 - i).boxed().toList();
        assertThat(changes(naite, bundle, "doc")).isEqualTo(all);
        assertThat(changes(naite, bundle, "same")).containsExactly(1L);
        assertThat(naite.blame(bundle, "doc", 301))
                .extracting(line -> line.changedIn().orElseThrow().version())
                .isEqualTo(all.reversed());
    }

    @Test
    void blamesNobodyForAnEmptyDocument() {
        Naite naite = naite();
        naite.save(bundle, 0, Map.of("doc", ""));
        naite.save(bundle, 1, Map.of("doc", "a"));

        assertThat(naite.blame(bundle, "doc", 1)).isEmpty();
        assertThat(blame(naite, bundle, "doc", 2)).containsExactly("2 a");
        assertThat(changes(naite, bundle, "doc")).containsExactly(2L, 1L);
    }

    @Test
    void tellsAMissingDocumentFromAMissingVersion() {
        Naite naite = naite();
        naite.save(bundle, 0, Map.of("doc", "a"));
        naite.save(bundle, 1, Map.of());

        assertThatExceptionOfType(DocumentNotFoundException.class)
                .isThrownBy(() -> naite.blame(bundle, "doc", 2))
                .withMessageContaining("'doc'")
                .satisfies(e -> assertThat(e.bundle()).hasValue(bundle))
                .satisfies(e -> assertThat(e.version()).isEqualTo(2))
                .satisfies(e -> assertThat(e.key()).isEqualTo("doc"));
        for (long version : new long[] {-1, 0, 3}) {
            assertThatExceptionOfType(VersionNotFoundException.class)
                    .isThrownBy(() -> naite.blame(bundle, "doc", version));
        }
    }

    @Test
    void rejectsInvalidQuestionsAboutADocument() {
        Naite naite = withVersions(1);

        assertThatIllegalArgumentException().isThrownBy(() -> naite.versions(bundle, "n", 1, 0));
        assertThatIllegalArgumentException().isThrownBy(() -> naite.versions(bundle, null));
        assertThatIllegalArgumentException().isThrownBy(() -> naite.versions(bundle, ""));
        assertThatIllegalArgumentException().isThrownBy(() -> naite.versions(null, "n"));
        assertThatIllegalArgumentException().isThrownBy(() -> naite.blame(bundle, null, 1));
        assertThatIllegalArgumentException().isThrownBy(() -> naite.blame(null, "n", 1));
    }

    @Test
    void copiesWhatItIsGivenAndProtectsWhatItReturns() {
        Naite naite = naite();
        Map<String, String> state = new HashMap<>(Map.of("a", "1"));
        naite.save(bundle, 0, state);
        state.put("a", "changed later");
        Map<String, String> documents = naite.latest(bundle).orElseThrow().documents();

        assertThat(documents).isEqualTo(Map.of("a", "1"));
        assertThatExceptionOfType(UnsupportedOperationException.class).isThrownBy(() -> documents.put("a", "2"));
    }

    @Test
    void rejectsInvalidInput() {
        Naite naite = naite();
        Map<String, String> nullText = new HashMap<>();
        nullText.put("a", null);
        Map<String, String> nullKey = new HashMap<>();
        nullKey.put(null, "a");

        assertThatIllegalArgumentException().isThrownBy(() -> naite.save(bundle, 0, nullText));
        assertThatIllegalArgumentException().isThrownBy(() -> naite.save(bundle, 0, nullKey));
        assertThatIllegalArgumentException().isThrownBy(() -> naite.save(bundle, 0, (Map<String, String>) null));
        assertThatIllegalArgumentException().isThrownBy(() -> naite.save(bundle, 0, (Changes) null));
        assertThatIllegalArgumentException().isThrownBy(() -> naite.save(bundle, -1, Map.of()));
        assertThatIllegalArgumentException().isThrownBy(() -> naite.save("", 0, Map.of()));
        assertThatIllegalArgumentException().isThrownBy(() -> naite.save(bundle, 0, Map.of(), null));
        assertThatIllegalArgumentException().isThrownBy(() -> naite.prune(bundle, null));
        assertThat(naite.versions(bundle)).isEmpty();
    }

    @Test
    void namesWhatAFailureIsAbout() {
        Naite naite = withVersions(2);

        assertThatExceptionOfType(VersionConflictException.class)
                .isThrownBy(() -> naite.save(bundle, 1, Map.of()))
                .satisfies(e -> assertThat(e.bundle()).hasValue(bundle));
        assertThatExceptionOfType(VersionNotFoundException.class)
                .isThrownBy(() -> naite.read(bundle, 7))
                .satisfies(e -> assertThat(e.bundle()).hasValue(bundle))
                .satisfies(e -> assertThat(e.version()).isEqualTo(7));
        assertThatIllegalArgumentException()
                .isThrownBy(() -> naite.save(bundle, 2, Map.of("ok", "", "large.md", "a".repeat(16 * MIB + 1))))
                .withMessageContaining("'large.md'");
        assertThatIllegalArgumentException()
                .isThrownBy(() -> naite.save(bundle, 2, Map.of("ok", "", "half.md", "\uD800")))
                .withMessageContaining("'half.md'");
    }

    @Test
    void limitsTheWholeBundle() {
        Naite naite = naite();
        String quarter = "a".repeat(16 * MIB);
        naite.save(bundle, 0, Map.of("1", quarter, "2", quarter, "3", quarter, "4", quarter));

        assertThatIllegalArgumentException()
                .isThrownBy(() -> naite.save(bundle, 1, Changes.builder().put("5", "a").build()));
        assertThat(naite.save(bundle, 1, Changes.builder().remove("1").put("5", "a").build())).isEqualTo(2);
    }

    @Test
    void readsVersionsAcrossManyKeyframes() {
        Naite naite = withVersions(400);
        for (long version = 1; version <= 400; version += 7) {
            assertThat(naite.read(bundle, version).documents())
                    .isEqualTo(Map.of("n", String.valueOf(version), "same", "그대로"));
        }
        naite.prune(bundle, Retention.maxVersions(150));
        assertThat(naite.read(bundle, 251).documents()).containsEntry("n", "251");
    }

    @ParameterizedTest
    @ValueSource(longs = {1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15, 16, 17, 18, 19, 20})
    void matchesFullCopiesOnRandomHistory(long seed) {
        new HistoryModel(naite(), bundle, seed).run(100);
    }
}
