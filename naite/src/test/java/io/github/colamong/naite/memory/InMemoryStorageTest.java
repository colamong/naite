package io.github.colamong.naite.memory;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.colamong.naite.Naite;
import io.github.colamong.naite.Retention;
import io.github.colamong.naite.StorageContract;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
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

    @Test
    void keepsVersionsOlderThanADatabaseCouldHold() {
        Clock clock = Clock.fixed(Instant.parse("-5000-01-01T00:00:00Z"), ZoneOffset.UTC);
        Naite naite = newNaite().clock(clock).build();
        naite.save(bundle, 0, Map.of("a", "1"));
        naite.save(bundle, 1, Map.of("a", "2"));

        assertThat(naite.prune(bundle, Retention.maxVersions(2))).isZero();
        assertThat(naite.prune(bundle, Retention.maxAge(Duration.ofSeconds(Long.MAX_VALUE)))).isZero();
    }
}
