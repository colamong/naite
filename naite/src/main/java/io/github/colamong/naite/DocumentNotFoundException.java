package io.github.colamong.naite;

/** The version exists, but it has no such document. */
public final class DocumentNotFoundException extends NaiteException {

    private static final long serialVersionUID = 1L;

    private final long version;
    private final String key;

    public DocumentNotFoundException(String bundle, long version, String key) {
        super(bundle, "version " + version + " of bundle '" + bundle + "' has no document '" + key + "'", null);
        this.version = version;
        this.key = key;
    }

    public long version() {
        return version;
    }

    public String key() {
        return key;
    }
}
