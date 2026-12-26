package io.github.colamong.naite;

/** The stored bytes do not match the version that was saved. */
public final class CorruptedVersionException extends NaiteException {

    private static final long serialVersionUID = 1L;

    public CorruptedVersionException(String message) {
        super(message, null);
    }

    public CorruptedVersionException(String message, Throwable cause) {
        super(message, cause);
    }
}
