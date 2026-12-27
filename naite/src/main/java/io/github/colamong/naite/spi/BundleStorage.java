package io.github.colamong.naite.spi;

import io.github.colamong.naite.VersionConflictException;
import io.github.colamong.naite.VersionInfo;
import java.sql.Connection;
import java.util.List;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.function.Function;

/** Stores rows. It does not know how versions are encoded. */
public interface BundleStorage {

    /**
     * Runs {@code work} while no one else can write the bundle, and then makes the changes it returns visible all at once.
     * If {@code work} throws, nothing changes. {@code work} may run more than once.
     *
     * @param expectedVersion the version the bundle must be at, or 0 if it must not exist
     * @param hint what {@code work} is about to replace
     * @param work returns what the new version changes
     * @throws VersionConflictException if the bundle is at another version
     */
    void write(String bundle, long expectedVersion, ContentHint hint, Function<WriteSession, HeadUpdate> work);

    /**
     * Reads what is needed to rebuild a version, as of a single moment.
     *
     * @param version the version to rebuild, or empty for the latest
     * @return empty if the bundle or the version does not exist
     */
    Optional<StoredVersion> load(String bundle, OptionalLong version);

    /** Lists versions up to {@code fromVersion}, newest first. */
    List<VersionInfo> versions(String bundle, long fromVersion, int limit);

    /** Lists the names of bundles that come after {@code after}, in the sort order of the storage. */
    List<String> bundles(String after, int limit);

    /** Removes the versions beyond {@code cutoff} and returns how many there were, or 0 if the bundle does not exist. */
    int prune(String bundle, Cutoff cutoff);

    /**
     * Returns a storage that remembers latest versions to answer faster, in about {@code maxBytes} of memory. It must
     * still give the answers that it would give without. A storage that has no use for this may return itself.
     *
     * @param maxBytes 0 to remember nothing
     */
    default BundleStorage withHeadCache(long maxBytes) {
        return this;
    }

    /**
     * Forgets what is remembered of the bundle, because it turned out to be damaged. A storage that {@link #on} returned
     * should pass this on to the one it came from.
     */
    default void forget(String bundle) {}

    /** Returns a storage that works inside the caller's transaction. */
    default BundleStorage on(Connection connection) {
        throw new UnsupportedOperationException("this storage does not use JDBC connections");
    }
}
