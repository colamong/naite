package io.github.colamong.naite.spi;

import io.github.colamong.naite.CorruptedVersionException;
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

    /**
     * Reads the rows of older versions, newest first, starting with {@code fromVersion}. It may return fewer than
     * {@code limit} rows, for example to save memory, but at least one if the version exists. If the version is missing
     * although an older one exists, it was lost and not pruned, so this throws a {@link CorruptedVersionException}.
     *
     * <p>Unless a storage implements this, each call returns one row and reads as much as {@link #load} does.
     *
     * @param fromVersion a version before the latest one
     * @return empty if the version does not exist
     */
    default List<HistoryRow> history(String bundle, long fromVersion, int limit) {
        Optional<StoredVersion> stored = load(bundle, OptionalLong.of(fromVersion));
        if (stored.isEmpty() && !versions(bundle, fromVersion, 1).isEmpty()) {
            throw new CorruptedVersionException("version " + fromVersion + " is missing from the history");
        }
        return stored.map(version -> List.of(version.rows().getLast())).orElse(List.of());
    }

    /** Lists versions up to {@code fromVersion}, newest first. */
    List<VersionInfo> versions(String bundle, long fromVersion, int limit);

    /** Lists the names of bundles that come after {@code after}, in the sort order of the storage. */
    List<String> bundles(String after, int limit);

    /**
     * Removes the versions beyond {@code cutoff}, which are always the oldest, all at once. A version that is missing while
     * an older one is still listed counts as lost.
     *
     * @return how many there were, or 0 if the bundle does not exist
     */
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
