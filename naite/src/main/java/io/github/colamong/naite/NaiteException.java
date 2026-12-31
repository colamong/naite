package io.github.colamong.naite;

import java.util.Optional;

/** Base type of the failures this library reports. Messages never contain document text. */
public abstract sealed class NaiteException extends RuntimeException
        permits VersionConflictException, VersionNotFoundException, DocumentNotFoundException,
                CorruptedVersionException, NewerFormatException, StorageException {

    private static final long serialVersionUID = 1L;

    private final String bundle;

    NaiteException(String bundle, String message, Throwable cause) {
        super(message, cause);
        this.bundle = bundle;
    }

    /** The name of the bundle that this is about, or empty if it is not about a single one. */
    public Optional<String> bundle() {
        return Optional.ofNullable(bundle);
    }
}
