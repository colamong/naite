package io.github.colamong.naite;

import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

import io.github.colamong.naite.memory.InMemoryStorage;
import io.github.colamong.naite.spi.BundleStorage;
import io.github.colamong.naite.spi.ContentHint;
import io.github.colamong.naite.spi.Cutoff;
import io.github.colamong.naite.spi.HeadUpdate;
import io.github.colamong.naite.spi.StoredVersion;
import io.github.colamong.naite.spi.WriteSession;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.function.Function;
import org.junit.jupiter.api.Test;

/** A storage that someone wrote for 0.3.0 keeps working, and answers every question that is new since then. */
class MinimalStorageTest extends StorageContract {

    private static final long NONE = 0;

    private final BundleStorage storage = new MinimalStorage(new InMemoryStorage(), NONE);

    @Override
    protected Naite.Builder newNaite() {
        return Naite.using(storage);
    }

    @Test
    void doesNotMistakeALostVersionForAPrunedOne() {
        BundleStorage complete = new InMemoryStorage();
        for (int version = 0; version < 3; version++) {
            Naite.using(complete).build().save("b", version, Map.of("a", "text " + version));
        }
        Naite naite = Naite.using(new MinimalStorage(complete, 2)).build();

        assertThatExceptionOfType(CorruptedVersionException.class).isThrownBy(() -> naite.versions("b", "a"));
        assertThatExceptionOfType(CorruptedVersionException.class).isThrownBy(() -> naite.versions("b", "a", 2, 9));
        assertThatExceptionOfType(CorruptedVersionException.class).isThrownBy(() -> naite.blame("b", "a", 3));
    }

    /** Implements only what has no default. It can lose a version. */
    private record MinimalStorage(BundleStorage storage, long lost) implements BundleStorage {

        @Override
        public void write(
                String bundle, long expectedVersion, ContentHint hint, Function<WriteSession, HeadUpdate> work) {
            storage.write(bundle, expectedVersion, hint, work);
        }

        @Override
        public Optional<StoredVersion> load(String bundle, OptionalLong version) {
            return version.equals(OptionalLong.of(lost)) ? Optional.empty() : storage.load(bundle, version);
        }

        @Override
        public List<VersionInfo> versions(String bundle, long fromVersion, int limit) {
            return storage.versions(bundle, fromVersion, Integer.MAX_VALUE).stream()
                    .filter(info -> info.version() != lost)
                    .limit(limit)
                    .toList();
        }

        @Override
        public List<String> bundles(String after, int limit) {
            return storage.bundles(after, limit);
        }

        @Override
        public int prune(String bundle, Cutoff cutoff) {
            return storage.prune(bundle, cutoff);
        }
    }
}
