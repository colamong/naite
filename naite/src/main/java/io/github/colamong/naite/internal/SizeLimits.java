package io.github.colamong.naite.internal;

import java.util.Map;

/**
 * How long new content may be. Content that was saved under higher limits stays usable: only what a caller changes counts,
 * and a bundle that is too long may still get shorter.
 */
public record SizeLimits(int documentBytes, long bundleBytes) {

    /** The most that the stored format can hold. */
    public static final SizeLimits HIGHEST = new SizeLimits(Limits.MAX_DOCUMENT_BYTES, Limits.MAX_BUNDLE_BYTES);

    public SizeLimits {
        requireBetweenOneAnd(Limits.MAX_DOCUMENT_BYTES, "document", documentBytes);
        requireBetweenOneAnd(Limits.MAX_BUNDLE_BYTES, "bundle", bundleBytes);
    }

    private static void requireBetweenOneAnd(long highest, String what, long bytes) {
        if (bytes < 1 || bytes > highest) {
            throw new IllegalArgumentException(
                    "the limit of a " + what + " must be between 1 and " + highest + " bytes, but is " + bytes);
        }
    }

    /**
     * Checks a change of a bundle.
     *
     * @param written the documents that are new or have another text
     */
    public void check(Map<String, byte[]> written, long bundleBytesBefore, long bundleBytesAfter) {
        written.forEach((key, text) -> {
            if (text.length > documentBytes) {
                throw new IllegalArgumentException("document '" + key + "' is longer than " + documentBytes + " UTF-8 bytes");
            }
        });
        if (bundleBytesAfter > bundleBytes && bundleBytesAfter > bundleBytesBefore) {
            throw new IllegalArgumentException(
                    "the documents of a bundle are longer than " + bundleBytes + " UTF-8 bytes");
        }
    }
}
