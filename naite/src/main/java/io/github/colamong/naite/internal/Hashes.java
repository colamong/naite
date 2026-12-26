package io.github.colamong.naite.internal;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.Comparator;
import java.util.Map;
import java.util.TreeMap;

/** SHA-256 hashes of documents and of whole bundle states. */
public final class Hashes {

    /** Orders keys by their UTF-8 bytes, which differs from {@link String#compareTo} for emoji. */
    public static final Comparator<String> KEY_ORDER =
            (a, b) -> Arrays.compareUnsigned(a.getBytes(StandardCharsets.UTF_8), b.getBytes(StandardCharsets.UTF_8));

    private Hashes() {}

    public static byte[] document(byte[] utf8) {
        return document(utf8, utf8.length);
    }

    /** Hashes the first {@code length} bytes. */
    static byte[] document(byte[] utf8, int length) {
        MessageDigest digest = sha256();
        digest.update(utf8, 0, length);
        return digest.digest();
    }

    /** Hashes keys and document hashes, so unchanged documents need not be read. */
    public static byte[] state(Map<String, byte[]> documentHashes) {
        TreeMap<byte[], byte[]> sorted = new TreeMap<>(Arrays::compareUnsigned);
        documentHashes.forEach((key, hash) -> sorted.put(key.getBytes(StandardCharsets.UTF_8), hash));
        MessageDigest digest = sha256();
        sorted.forEach((key, hash) -> {
            digest.update(ByteBuffer.allocate(Integer.BYTES).putInt(key.length).flip());
            digest.update(key);
            digest.update(hash);
        });
        return digest.digest();
    }

    private static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("every Java platform must support SHA-256", e);
        }
    }
}
