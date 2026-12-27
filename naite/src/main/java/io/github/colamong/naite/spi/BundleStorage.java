package io.github.colamong.naite.spi;

import io.github.colamong.naite.Retention;
import io.github.colamong.naite.VersionConflictException;
import io.github.colamong.naite.VersionInfo;
import java.sql.Connection;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.function.Function;

/** Stores rows. It does not know how versions are encoded. */
public interface BundleStorage {

    /**
     * Runs {@code work} while no one else can write the bundle, and makes its changes visible all at once.
     * If {@code work} throws, nothing changes.
     *
     * @param expectedVersion the version the bundle must be at, or 0 if it must not exist
     * @param hint what {@code work} is about to replace
     * @throws VersionConflictException if the bundle is at another version
     */
    <R> R write(String bundle, long expectedVersion, ContentHint hint, Function<WriteSession, R> work);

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
    default List<String> bundles(String after, int limit) {
        throw new UnsupportedOperationException("this storage does not list bundles");
    }

    /**
     * Removes the versions that {@code retention} does not keep and returns how many there were. The age of a version counts
     * from {@code createdAt} of the next one.
     */
    int prune(String bundle, Retention retention, Instant now);

    /** Returns a storage that works inside the caller's transaction. */
    default BundleStorage on(Connection connection) {
        throw new UnsupportedOperationException("this storage does not use JDBC connections");
    }
}
