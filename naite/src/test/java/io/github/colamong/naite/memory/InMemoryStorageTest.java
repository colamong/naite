package io.github.colamong.naite.memory;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.colamong.naite.Naite;
import io.github.colamong.naite.StorageContract;
import java.util.Map;
import org.junit.jupiter.api.Test;

class InMemoryStorageTest extends StorageContract {

    private final InMemoryStorage storage = new InMemoryStorage();

    @Override
    protected Naite.Builder newNaite() {
        return Naite.using(storage);
    }

    @Test
    void savesAtOnceThroughAConnection() {
        Naite naite = Naite.inMemory().build();

        assertThat(naite.on(null).save(bundle, 0, Map.of("a", "1"))).isEqualTo(1);
        assertThat(naite.latest(bundle).orElseThrow().documents()).isEqualTo(Map.of("a", "1"));
    }
}
