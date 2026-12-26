package io.github.colamong.naite.memory;

import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

import io.github.colamong.naite.Naite;
import io.github.colamong.naite.StorageContract;
import org.junit.jupiter.api.Test;

class InMemoryStorageTest extends StorageContract {

    private final InMemoryStorage storage = new InMemoryStorage();

    @Override
    protected Naite.Builder newNaite() {
        return Naite.using(storage);
    }

    @Test
    void hasNoConnections() {
        assertThatExceptionOfType(UnsupportedOperationException.class)
                .isThrownBy(() -> Naite.inMemory().build().on(null));
    }
}
