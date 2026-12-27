package io.github.colamong.naite;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.colamong.naite.internal.Edit;
import io.github.colamong.naite.internal.VersionWriter;
import io.github.colamong.naite.memory.InMemoryStorage;
import io.github.colamong.naite.spi.BundleStorage;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.Random;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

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
    void comparesWhateverItCanRead() {
        InMemoryStorage storage = new InMemoryStorage();
        String key = "k".repeat(2000); // Saving refuses it, but a storage of your own may hold it.
        Edit edit = Edit.replace(Map.of(key, new byte[] {'1'}));
        storage.write("b", 0, edit.hint(), session ->
                VersionWriter.save(session, edit, Commit.none(), Optional.empty(), Instant.EPOCH));
        Naite naite = Naite.using(storage).build();
        naite.save("b", 1, Map.of());

        assertThat(naite.read("b", 1).documents()).containsOnlyKeys(key);
        assertThat(naite.diff("b", 1, 2).changes()).containsExactly(Map.entry(key, new DocumentChange.Removed("1")));
        assertThat(naite.diff("b", 2, 1).changes()).containsExactly(Map.entry(key, new DocumentChange.Added("1")));
    }

    private BundleStorage countingLoads(BundleStorage storage) {
        return (BundleStorage) Proxy.newProxyInstance(
                getClass().getClassLoader(), new Class<?>[] {BundleStorage.class}, (proxy, method, arguments) -> {
                    if (method.getName().equals("load")) {
                        loads.incrementAndGet();
                    }
                    try {
                        return method.invoke(storage, arguments);
                    } catch (InvocationTargetException e) {
                        throw e.getCause();
                    }
                });
    }
}
