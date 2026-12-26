package io.github.colamong.naite.internal;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;

/**
 * Decodes documents that this library encoded itself.
 *
 * <p>The JDK is fastest for pure ASCII, but handles one byte at a time once a text contains a single wider character.
 * Most documents that are not in English do, so this class keeps taking eight ASCII bytes at a time.
 */
final class Utf8 {

    private static final VarHandle LONG =
            MethodHandles.byteArrayViewVarHandle(long[].class, ByteOrder.nativeOrder());
    private static final int WORD = Long.BYTES;
    private static final int BLOCK = 4 * WORD;
    /** The top bit of each of eight bytes. It is set in every byte of a character outside ASCII. */
    private static final long NOT_ASCII = 0x8080808080808080L;

    private Utf8() {}

    /** Decodes the first {@code length} bytes. Never throws, but the result is unspecified for malformed input. */
    static String decode(byte[] bytes, int length) {
        if (isAscii(bytes, length)) {
            return new String(bytes, 0, length, StandardCharsets.UTF_8);
        }
        char[] chars = new char[length]; // No character takes more chars than bytes.
        int in = 0;
        int out = 0;
        while (in < length) {
            while (in + WORD <= length && (word(bytes, in) & NOT_ASCII) == 0) {
                for (int i = 0; i < WORD; i++) {
                    chars[out + i] = (char) bytes[in + i];
                }
                in += WORD;
                out += WORD;
            }
            int blockEnd = Math.min(length, in + WORD);
            while (in < blockEnd) {
                int first = bytes[in];
                if (first >= 0) {
                    chars[out++] = (char) first;
                    in++;
                    continue;
                }
                int width = first >= (byte) 0xF0 ? 4 : first >= (byte) 0xE0 ? 3 : 2;
                if (in + width > length) {
                    return new String(bytes, 0, length, StandardCharsets.UTF_8); // Cut short, so malformed.
                }
                switch (width) {
                    case 2 -> chars[out++] = (char) ((first & 0x1F) << 6 | next(bytes, in + 1));
                    case 3 -> chars[out++] =
                            (char) ((first & 0x0F) << 12 | next(bytes, in + 1) << 6 | next(bytes, in + 2));
                    default -> {
                        int codePoint = (first & 0x07) << 18
                                | next(bytes, in + 1) << 12
                                | next(bytes, in + 2) << 6
                                | next(bytes, in + 3);
                        chars[out++] = Character.highSurrogate(codePoint);
                        chars[out++] = Character.lowSurrogate(codePoint);
                    }
                }
                in += width;
            }
        }
        return new String(chars, 0, out);
    }

    private static boolean isAscii(byte[] bytes, int length) {
        int i = 0;
        for (; i + BLOCK <= length; i += BLOCK) {
            long block = word(bytes, i) | word(bytes, i + WORD) | word(bytes, i + 2 * WORD) | word(bytes, i + 3 * WORD);
            if ((block & NOT_ASCII) != 0) {
                return false;
            }
        }
        for (; i < length; i++) {
            if (bytes[i] < 0) {
                return false;
            }
        }
        return true;
    }

    private static long word(byte[] bytes, int offset) {
        return (long) LONG.get(bytes, offset);
    }

    /** The six bits that a continuation byte carries. */
    private static int next(byte[] bytes, int offset) {
        return bytes[offset] & 0x3F;
    }
}
