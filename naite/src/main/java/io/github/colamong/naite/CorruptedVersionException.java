package io.github.colamong.naite;

/** The stored bytes do not match the version that was saved. */
public final class CorruptedVersionException extends NaiteException {

    private static final long serialVersionUID = 1L;

    public CorruptedVersionException(String message) {
        super(null, message, null);
    }

    public CorruptedVersionException(String message, Throwable cause) {
        super(null, message, cause);
    }

    /** Names the bundle. Damage is found where only its rows are known. */
    CorruptedVersionException(String bundle, CorruptedVersionException found) {
        super(bundle, "bundle '" + bundle + "': " + found.getMessage(), found);
    }
}
