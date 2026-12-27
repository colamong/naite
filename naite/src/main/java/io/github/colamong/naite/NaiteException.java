package io.github.colamong.naite;

/** Base type of the failures this library reports. Messages never contain document text. */
public abstract sealed class NaiteException extends RuntimeException
        permits VersionConflictException, VersionNotFoundException, CorruptedVersionException,
                NewerFormatException, StorageException {

    private static final long serialVersionUID = 1L;

    NaiteException(String message, Throwable cause) {
        super(message, cause);
    }
}
