package io.github.colamong.naite;

/** The bundle or the version does not exist, or the version was removed by retention. */
public final class VersionNotFoundException extends NaiteException {

    private static final long serialVersionUID = 1L;

    public VersionNotFoundException(String bundle, long version) {
        super("bundle '" + bundle + "' has no version " + version, null);
    }
}
