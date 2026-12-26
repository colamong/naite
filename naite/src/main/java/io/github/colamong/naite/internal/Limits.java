package io.github.colamong.naite.internal;

import io.github.colamong.naite.Commit;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;

/** Input limits. Every violation is an {@link IllegalArgumentException}. */
public final class Limits {

    public static final int MAX_DOCUMENT_BYTES = 16 * 1024 * 1024;
    public static final long MAX_BUNDLE_BYTES = 64L * 1024 * 1024;
    static final int MAX_NAME_BYTES = 1024;
    static final int MAX_MESSAGE_BYTES = 8 * 1024;

    private Limits() {}

    public static void bundleName(String name) {
        name("bundle name", name);
    }

    public static void documentKey(String key) {
        name("document key", key);
    }

    /** Returns the UTF-8 bytes of the text. */
    public static byte[] documentText(String text) {
        return utf8("document text", text, MAX_DOCUMENT_BYTES);
    }

    static void bundleSize(long bytes) {
        if (bytes > MAX_BUNDLE_BYTES) {
            throw new IllegalArgumentException(
                    "the documents of a bundle are longer than " + MAX_BUNDLE_BYTES + " UTF-8 bytes");
        }
    }

    public static void commit(Commit commit) {
        if (commit == null) {
            throw new IllegalArgumentException("commit must not be null; use Commit.none()");
        }
        commit.author().ifPresent(author -> withoutNul("author", author, MAX_NAME_BYTES));
        commit.message().ifPresent(message -> withoutNul("message", message, MAX_MESSAGE_BYTES));
    }

    private static void name(String what, String value) {
        if (value != null && value.isEmpty()) {
            throw new IllegalArgumentException(what + " must not be empty");
        }
        withoutNul(what, value, MAX_NAME_BYTES);
    }

    private static void withoutNul(String what, String value, int maxBytes) {
        utf8(what, value, maxBytes);
        if (value.indexOf('\0') >= 0) {
            throw new IllegalArgumentException(what + " must not contain NUL");
        }
    }

    private static byte[] utf8(String what, String value, int maxBytes) {
        if (value == null) {
            throw new IllegalArgumentException(what + " must not be null");
        }
        // A char never takes less than one byte, so this avoids encoding hopeless input.
        if (value.length() > maxBytes) {
            throw tooLong(what, maxBytes);
        }
        ByteBuffer encoded;
        try {
            encoded = StandardCharsets.UTF_8
                    .newEncoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .encode(CharBuffer.wrap(value));
        } catch (CharacterCodingException e) {
            throw new IllegalArgumentException(what + " contains an unpaired surrogate", e);
        }
        if (encoded.remaining() > maxBytes) {
            throw tooLong(what, maxBytes);
        }
        byte[] bytes = new byte[encoded.remaining()];
        encoded.get(bytes);
        return bytes;
    }

    private static IllegalArgumentException tooLong(String what, int maxBytes) {
        return new IllegalArgumentException(what + " is longer than " + maxBytes + " UTF-8 bytes");
    }
}
