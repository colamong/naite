package io.github.colamong.naite;

/**
 * The version is stored in a format with a higher number than this naite knows, most likely because a newer naite saved
 * it. Upgrade naite, and do not call {@link Naite#repair}. Damage to the one byte that holds the number looks the same. So
 * if no newer naite ever used the database, the version is damaged.
 */
public final class NewerFormatException extends NaiteException {

    private static final long serialVersionUID = 1L;

    public NewerFormatException(String message) {
        super(null, message, null);
    }

    NewerFormatException(String bundle, NewerFormatException found) {
        super(bundle, "bundle '" + bundle + "': " + found.getMessage(), found);
    }
}
