package io.github.colamong.naite;

/** The database failed. The cause is the original {@link java.sql.SQLException}. */
public final class StorageException extends NaiteException {

    private static final long serialVersionUID = 1L;

    public StorageException(String message, Throwable cause) {
        super(null, message, cause);
    }
}
