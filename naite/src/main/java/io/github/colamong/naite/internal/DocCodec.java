package io.github.colamong.naite.internal;

import com.github.luben.zstd.Zstd;
import com.github.luben.zstd.ZstdCompressCtx;
import com.github.luben.zstd.ZstdDecompressCtx;
import com.github.luben.zstd.ZstdDictContentType;
import com.github.luben.zstd.ZstdException;
import io.github.colamong.naite.CorruptedVersionException;

/**
 * Compresses documents, alone or against another version of them.
 *
 * <p>Creating the native contexts costs more than using them on a small document, so one instance serves
 * all documents of one save or one read. It must not be shared between threads.
 */
public final class DocCodec implements AutoCloseable {

    static final int LEVEL = 3;

    /**
     * Small documents are stored without entropy coding. Building its tables takes most of the time that reading
     * a small document needs, and saves little.
     */
    private static final int SMALL_DOCUMENT_LEVEL = -1;

    private static final int SMALL_DOCUMENT_BYTES = 4 * 1024;

    private static final int MIN_WINDOW_LOG = 10;
    private static final int MAX_WINDOW_LOG = 27;
    /** What zstd uses at level 3. */
    private static final int DEFAULT_HASH_LOG = 17;
    /** zstd indexes only the last 2^(hashLog + 3) bytes of a dictionary. */
    private static final int INDEXED_BYTES_PER_HASH_LOG = 3;

    private ZstdCompressCtx compressor;
    private ZstdDecompressCtx decompressor;

    public byte[] full(byte[] raw) {
        return compressor()
                .setLevel(raw.length <= SMALL_DOCUMENT_BYTES ? SMALL_DOCUMENT_LEVEL : LEVEL)
                .compress(raw);
    }

    /** Encodes {@code target} so that it can be rebuilt from {@code base}. */
    public byte[] delta(byte[] base, byte[] target) {
        return compressor()
                .setLevel(LEVEL)
                .setWindowLog(Math.clamp(ceilLog2(base.length + target.length), MIN_WINDOW_LOG, MAX_WINDOW_LOG))
                .setHashLog(Math.max(DEFAULT_HASH_LOG, ceilLog2(base.length) - INDEXED_BYTES_PER_HASH_LOG))
                .loadDict(base, ZstdDictContentType.RAW_CONTENT)
                .compress(target);
    }

    public byte[] expandFull(byte[] frame, int size) {
        return expand(decompressor(), frame, size);
    }

    /** Expands into the first {@code size} bytes of {@code target}, which must be large enough. */
    void expandFull(byte[] frame, byte[] target, int size) {
        int expanded;
        try {
            expanded = decompressor().decompressByteArray(target, 0, size, frame, 0, frame.length);
        } catch (ZstdException e) {
            throw new CorruptedVersionException("stored document cannot be decompressed", e);
        }
        requireSize(expanded, size);
    }

    public byte[] expandDelta(byte[] base, byte[] frame, int size) {
        return expand(decompressor().loadDict(base, ZstdDictContentType.RAW_CONTENT), frame, size);
    }

    /** Resetting drops the dictionary and the parameters of the document before. */
    private ZstdCompressCtx compressor() {
        if (compressor == null) {
            compressor = new ZstdCompressCtx();
        } else {
            compressor.reset();
        }
        return compressor;
    }

    private ZstdDecompressCtx decompressor() {
        if (decompressor == null) {
            decompressor = new ZstdDecompressCtx();
        } else {
            decompressor.reset();
        }
        return decompressor;
    }

    @Override
    public void close() {
        if (compressor != null) {
            compressor.close();
        }
        if (decompressor != null) {
            decompressor.close();
        }
    }

    private static byte[] expand(ZstdDecompressCtx context, byte[] frame, int size) {
        requireDeclaredSize(frame, size);
        byte[] raw;
        try {
            raw = context.decompress(frame, size);
        } catch (ZstdException e) {
            throw new CorruptedVersionException("stored document cannot be decompressed", e);
        }
        requireSize(raw.length, size);
        return raw;
    }

    /** Must come before allocating {@code size} bytes, because a damaged size can be huge. */
    static void requireDeclaredSize(byte[] frame, int size) {
        if (size > Limits.MAX_DOCUMENT_BYTES) {
            throw new CorruptedVersionException(
                    "stored document is longer than " + Limits.MAX_DOCUMENT_BYTES + " bytes");
        }
        if (size < 0 || frame.length == 0 || Zstd.getFrameContentSize(frame) != size) {
            throw new CorruptedVersionException("stored document does not declare " + size + " bytes");
        }
    }

    private static void requireSize(int actual, int expected) {
        if (actual != expected) {
            throw new CorruptedVersionException(
                    "stored document has " + actual + " bytes instead of " + expected);
        }
    }

    private static int ceilLog2(int value) {
        return value <= 1 ? 0 : Integer.SIZE - Integer.numberOfLeadingZeros(value - 1);
    }
}
