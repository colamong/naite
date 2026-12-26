package io.github.colamong.naite;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.colamong.naite.memory.InMemoryStorage;
import io.github.colamong.naite.spi.BundleStorage;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.util.Map;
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
