package io.github.colamong.naite;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import io.github.colamong.naite.internal.Edit;
import io.github.colamong.naite.internal.SizeLimits;
import io.github.colamong.naite.internal.VersionWriter;
import io.github.colamong.naite.memory.InMemoryStorage;
import io.github.colamong.naite.spi.BundleStorage;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Random;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;
import java.util.stream.LongStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

class NaiteTest {

    private final AtomicInteger loads = new AtomicInteger();

    @Test
    void comparesVersionsWithoutReadingTheirCommonRowsTwice() {
        Naite naite = Naite.using(countingLoads(new InMemoryStorage())).build();
        // Large enough that five versions need no keyframe.
        String same = new Random(1).ints(2000, 'a', 'z').mapToObj(Character::toString).collect(Collectors.joining());
        for (int version = 0; version < 5; version++) {
            naite.save("b", version, Map.of("a", "text " + version, "same", same));
        }

        assertThat(naite.diff("b", 2, 4).changes()).containsOnlyKeys("a");
        assertThat(loads).hasValue(1);
        assertThat(naite.diff("b", 5, 1).changes()).containsOnlyKeys("a");
        assertThat(loads).hasValue(2);
    }

    @Test
    void followsADocumentWithoutRebuildingEachVersion() {
        AtomicInteger parts = new AtomicInteger();
        BundleStorage storage = calling(countingLoads(new InMemoryStorage()), "history", parts::incrementAndGet);
        Naite naite = Naite.using(storage).build();
        for (int version = 0; version < 250; version++) {
            naite.save("b", version, Map.of("a", "text " + version));
        }

        assertThat(naite.versions("b", "a")).hasSize(250);
        assertThat(loads).hasValue(1);
        assertThat(parts).hasValueLessThan(5);
    }

    /** The rows are read in parts, and retention may remove the rest in between. */
    @Test
    void followsADocumentWhileItsHistoryIsPruned() {
        InMemoryStorage storage = new InMemoryStorage();
        Naite other = Naite.using(storage).build();
        for (int version = 0; version < 250; version++) {
            other.save("b", version, Map.of("a", "first\ntext " + version));
        }
        Naite naite = Naite.using(calling(
                        storage, "history", () -> other.prune("b", Retention.maxVersions(20))))
                .build();

        List<Long> seen = naite.versions("b", "a").stream().map(VersionInfo::version).toList();

        assertThat(seen).startsWith(250L, 249L).hasSizeLessThan(249);
        assertThat(seen).isEqualTo(LongStream.range(0, seen.size()).map(i -> 250 - i).boxed().toList());
        assertThat(naite.blame("b", "a", 250))
                .extracting(line -> line.changedIn().map(VersionInfo::version))
                .containsExactly(Optional.empty(), Optional.of(250L));
    }

    /** Others may save and prune faster than this can look up a version and read it. */
    @Test
    @Timeout(value = 5, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void findsWhereToStartWhileOthersKeepPruning() {
        InMemoryStorage storage = new InMemoryStorage();
        Naite other = Naite.using(storage).retention(Retention.maxVersions(2)).build();
        AtomicInteger latest = new AtomicInteger();
        Runnable saveAnother = () -> other.save("b", latest.getAndIncrement(), Map.of("a", "text " + latest));
        saveAnother.run();
        saveAnother.run();
        Runnable outrun = () -> {
            saveAnother.run();
            saveAnother.run();
        };
        Naite naite = Naite.using(calling(storage, "versions", outrun)).build();

        assertThat(naite.versions("b", "a")).isNotEmpty();
    }

    @Test
    void findsNothingWhereOthersHaveJustPruned() {
        InMemoryStorage storage = new InMemoryStorage();
        Naite other = Naite.using(storage).build();
        for (int version = 0; version < 3; version++) {
            other.save("b", version, Map.of("a", "text " + version));
        }
        Naite naite = Naite.using(calling(storage, "load", () -> other.prune("b", Retention.maxVersions(1))))
                .build();

        assertThat(naite.versions("b", "a", 2, 9)).isEmpty();
    }

    /** A snapshot in a log must not write the documents there. */
    @Test
    void printsASnapshotWithoutText() {
        Instant time = Instant.parse("2026-01-01T00:00:00Z");
        Naite naite = Naite.inMemory().clock(Clock.fixed(time, ZoneOffset.UTC)).build();
        naite.save("b", 0, Map.of("a.md", "secret"), Commit.by("kim").message("first"));

        assertThat(naite.latest("b").orElseThrow())
                .hasToString("Snapshot[version=1, createdAt=2026-01-01T00:00:00Z, author=kim, message=first,"
                        + " documents=1 [a.md]]");
    }

    @Test
    void comparesWhateverItCanRead() {
        InMemoryStorage storage = new InMemoryStorage();
        String key = "k".repeat(2000); // Saving refuses it, but a storage of your own may hold it.
        Edit edit = Edit.replace(Map.of(key, new byte[] {'1'}));
        storage.write("b", 0, edit.hint(false), session ->
                VersionWriter.save(session, edit, SizeLimits.HIGHEST, Commit.none(), Optional.empty(), Instant.EPOCH));
        Naite naite = Naite.using(storage).build();
        naite.save("b", 1, Map.of());

        assertThat(naite.read("b", 1).documents()).containsOnlyKeys(key);
        assertThat(naite.diff("b", 1, 2).changes()).containsExactly(Map.entry(key, new DocumentChange.Removed("1")));
        assertThat(naite.diff("b", 2, 1).changes()).containsExactly(Map.entry(key, new DocumentChange.Added("1")));
    }

    @Test
    void keepsWhatWasSavedBeforeTheLimitsWereLowered() {
        InMemoryStorage storage = new InMemoryStorage();
        String large = "x".repeat(100);
        Naite.using(storage).build().save("b", 0, Map.of("large", large, "small", "1"));
        Naite naite = Naite.using(storage).maxDocumentBytes(10).maxBundleBytes(20).build();

        assertThat(naite.latest("b").orElseThrow().documents()).containsEntry("large", large);
        Map<String, String> edited = Map.of("large", large, "small", "2");
        assertThat(naite.diff(naite.read("b", 1).documents(), edited).changes()).containsOnlyKeys("small");
        assertThat(naite.save("b", 1, edited)).isEqualTo(2);
        assertThat(naite.save("b", 2, Changes.builder().put("small", "").build())).isEqualTo(3);
        assertThatIllegalArgumentException().isThrownBy(() -> naite.save("b", 3, Changes.builder().put("small", "12").build()));
        assertThatIllegalArgumentException().isThrownBy(() -> naite.save("b", 3, Map.of("large", "x".repeat(99))));
        assertThat(naite.save("b", 3, Map.of())).isEqualTo(4);
        assertThat(naite.restore("b", 1, 4)).isEqualTo(5);
        assertThat(naite.repair("b", 5, Map.of("large", large), Commit.none())).isEqualTo(6);
    }

    @Test
    void appliesTheLimitsInsideTheTransactionOfTheCaller() {
        Naite naite = Naite.inMemory().maxDocumentBytes(1).build();

        assertThatIllegalArgumentException().isThrownBy(() -> naite.on(null).save("b", 0, Map.of("a", "12")));
    }

    @Test
    void acceptsOnlyLimitsThatTheFormatCanHold() {
        Naite.Builder builder = Naite.inMemory().maxDocumentBytes(16 * 1024 * 1024).maxBundleBytes(64L * 1024 * 1024);

        assertThatIllegalArgumentException().isThrownBy(() -> builder.maxDocumentBytes(0));
        assertThatIllegalArgumentException().isThrownBy(() -> builder.maxDocumentBytes(16 * 1024 * 1024 + 1));
        assertThatIllegalArgumentException().isThrownBy(() -> builder.maxBundleBytes(0));
        assertThatIllegalArgumentException().isThrownBy(() -> builder.maxBundleBytes(64L * 1024 * 1024 + 1));
    }

    private BundleStorage countingLoads(BundleStorage storage) {
        return calling(storage, "load", loads::incrementAndGet);
    }

    private BundleStorage calling(BundleStorage storage, String methodName, Runnable afterwards) {
        return (BundleStorage) Proxy.newProxyInstance(
                getClass().getClassLoader(), new Class<?>[] {BundleStorage.class}, (proxy, method, arguments) -> {
                    try {
                        Object result = method.invoke(storage, arguments);
                        if (method.getName().equals(methodName)) {
                            afterwards.run();
                        }
                        return result;
                    } catch (InvocationTargetException e) {
                        throw e.getCause();
                    }
                });
    }
}
