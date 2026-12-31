package io.github.colamong.naite;

import io.github.colamong.naite.memory.InMemoryStorage;
import io.github.colamong.naite.spi.BundleStorage;
import io.github.colamong.naite.spi.ContentHint;
import io.github.colamong.naite.spi.Cutoff;
import io.github.colamong.naite.spi.HeadUpdate;
import io.github.colamong.naite.spi.StoredVersion;
import io.github.colamong.naite.spi.WriteSession;
import java.util.List;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.function.Function;

/** A storage that someone wrote for 0.3.0 keeps working, and answers every question that is new since then. */
class MinimalStorageTest extends StorageContract {

    private final BundleStorage storage = new MinimalStorage(new InMemoryStorage());

    @Override
    protected Naite.Builder newNaite() {
        return Naite.using(storage);
    }

    /** Implements only what has no default. */
    private record MinimalStorage(BundleStorage storage) implements BundleStorage {

        @Override
        public void write(
                String bundle, long expectedVersion, ContentHint hint, Function<WriteSession, HeadUpdate> work) {
            storage.write(bundle, expectedVersion, hint, work);
        }

        @Override
        public Optional<StoredVersion> load(String bundle, OptionalLong version) {
            return storage.load(bundle, version);
        }

        @Override
        public List<VersionInfo> versions(String bundle, long fromVersion, int limit) {
            return storage.versions(bundle, fromVersion, limit);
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
