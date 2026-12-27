package io.github.colamong.naite.internal;

import io.github.colamong.naite.CorruptedVersionException;
import io.github.colamong.naite.NewerFormatException;
import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * The bytes of a history row: how to get version v back from version v + 1.
 *
 * <p>Layout: format (1 byte), entry count, entries. Integers are unsigned LEB128.
 */
public final class UndoPayload {

    private static final byte FORMAT = 1;
    private static final byte DELTA = 1;
    private static final byte FULL = 2;
    private static final byte ABSENT = 3;

    private UndoPayload() {}

    public sealed interface Entry {

        int id();

        /** The document exists in both versions; {@code frame} is encoded against v + 1. */
        record Delta(int id, int size, byte[] frame) implements Entry {}

        /** The whole document, readable without v + 1. */
        record Full(int id, String key, int size, byte[] frame) implements Entry {}

        /** The document exists only in v + 1. */
        record Absent(int id) implements Entry {}
    }

    public static byte[] encode(List<Entry> entries) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(FORMAT);
        writeInt(out, entries.size());
        for (Entry entry : entries) {
            switch (entry) {
                case Entry.Delta(int id, int size, byte[] frame) -> {
                    out.write(DELTA);
                    writeInt(out, id);
                    writeInt(out, size);
                    writeBytes(out, frame);
                }
                case Entry.Full(int id, String key, int size, byte[] frame) -> {
                    out.write(FULL);
                    writeInt(out, id);
                    writeBytes(out, key.getBytes(StandardCharsets.UTF_8));
                    writeInt(out, size);
                    writeBytes(out, frame);
                }
                case Entry.Absent(int id) -> {
                    out.write(ABSENT);
                    writeInt(out, id);
                }
            }
        }
        return out.toByteArray();
    }

    /**
     * Throws {@link CorruptedVersionException} for anything {@link #encode} cannot have written, except for a higher
     * format number. That is most likely not damage, and a caller who takes it for damage might repair a healthy bundle.
     */
    public static List<Entry> decode(byte[] payload) {
        Reader in = new Reader(ByteBuffer.wrap(payload));
        byte format = in.readByte();
        if (format > FORMAT) {
            throw new NewerFormatException("stored in format " + format + ", which only a newer naite can read; upgrade naite");
        }
        if (format != FORMAT) {
            throw new CorruptedVersionException("unknown payload format " + format);
        }
        int count = in.readInt();
        List<Entry> entries = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            byte type = in.readByte();
            int id = in.readInt();
            entries.add(switch (type) {
                case DELTA -> new Entry.Delta(id, in.readSize(), in.readBytes());
                case FULL -> new Entry.Full(id, in.readKey(), in.readSize(), in.readBytes());
                case ABSENT -> new Entry.Absent(id);
                default -> throw new CorruptedVersionException("unknown payload entry " + type);
            });
        }
        in.requireEnd();
        return entries;
    }

    private static void writeInt(ByteArrayOutputStream out, int value) {
        int rest = value;
        while ((rest & ~0x7F) != 0) {
            out.write(rest & 0x7F | 0x80);
            rest >>>= 7;
        }
        out.write(rest);
    }

    private static void writeBytes(ByteArrayOutputStream out, byte[] bytes) {
        writeInt(out, bytes.length);
        out.writeBytes(bytes);
    }

    private record Reader(ByteBuffer in) {

        byte readByte() {
            if (!in.hasRemaining()) {
                throw new CorruptedVersionException("payload ends too early");
            }
            return in.get();
        }

        int readInt() {
            long value = 0;
            for (int shift = 0; shift < 35; shift += 7) {
                byte next = readByte();
                value |= (long) (next & 0x7F) << shift;
                if (next >= 0) {
                    if (value > Integer.MAX_VALUE) {
                        break;
                    }
                    return (int) value;
                }
            }
            throw new CorruptedVersionException("payload integer is too large");
        }

        int readSize() {
            int size = readInt();
            if (size > Limits.MAX_DOCUMENT_BYTES) {
                throw new CorruptedVersionException("payload names a document of " + size + " bytes");
            }
            return size;
        }

        byte[] readBytes() {
            int length = readInt();
            if (length > in.remaining()) {
                throw new CorruptedVersionException("payload ends too early");
            }
            byte[] bytes = new byte[length];
            in.get(bytes);
            return bytes;
        }

        String readKey() {
            try {
                return StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(readBytes())).toString();
            } catch (CharacterCodingException e) {
                throw new CorruptedVersionException("payload document key is not UTF-8", e);
            }
        }

        void requireEnd() {
            if (in.hasRemaining()) {
                throw new CorruptedVersionException("payload has " + in.remaining() + " extra bytes");
            }
        }
    }
}
