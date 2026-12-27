package io.github.colamong.naite;

/** The bundle or the version does not exist, or the version was removed by retention. */
public final class VersionNotFoundException extends NaiteException {

    private static final long serialVersionUID = 1L;

    private final long version;

    public VersionNotFoundException(String bundle, long version) {
        super(bundle, "bundle '" + bundle + "' has no version " + version, null);
        this.version = version;
    }

    public long version() {
        return version;
    }
}
