package io.github.colamong.naite;

/**
 * A newer version of naite saved this, in a format that this version does not know. Upgrade naite. The version is most
 * likely not damaged, so do not call {@link Naite#repair}; only if no newer naite ever used the database, it is.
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
