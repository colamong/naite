package io.github.colamong.naite;

import java.util.OptionalLong;

/** Someone else saved a version first. Nothing was written. Read the latest version and try again. */
public final class VersionConflictException extends NaiteException {

    private static final long serialVersionUID = 1L;
    private static final long UNKNOWN = -1;

    private final long expectedVersion;
    private final long actualVersion;

    private VersionConflictException(String bundle, long expectedVersion, long actualVersion, Throwable cause) {
        super(
                bundle,
                "bundle '" + bundle + "' is not at version " + expectedVersion
                        + (actualVersion == UNKNOWN ? "" : " but at " + actualVersion),
                cause);
        this.expectedVersion = expectedVersion;
        this.actualVersion = actualVersion;
    }

    public VersionConflictException(String bundle, long expectedVersion, long actualVersion) {
        this(bundle, expectedVersion, actualVersion, null);
    }

    /** For conflicts where the database does not tell which version won. */
    public VersionConflictException(String bundle, long expectedVersion, Throwable cause) {
        this(bundle, expectedVersion, UNKNOWN, cause);
    }

    public long expectedVersion() {
        return expectedVersion;
    }

    /** The version the bundle is at, 0 if it does not exist, or empty if unknown. */
    public OptionalLong actualVersion() {
        return actualVersion == UNKNOWN ? OptionalLong.empty() : OptionalLong.of(actualVersion);
    }
}
