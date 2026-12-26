package io.github.colamong.naite.internal;

import com.github.luben.zstd.ZstdCompressCtx;
import com.github.luben.zstd.ZstdDecompressCtx;
import com.github.luben.zstd.ZstdDictContentType;
import com.github.luben.zstd.ZstdException;
import io.github.colamong.naite.CorruptedVersionException;

/** Compresses one document, alone or against another version of it. */
public final class DocCodec {

    static final int LEVEL = 3;

    private static final int MIN_WINDOW_LOG = 10;
    private static final int MAX_WINDOW_LOG = 27;
    /** What zstd uses at level 3. */
    private static final int DEFAULT_HASH_LOG = 17;
    /** zstd indexes only the last 2^(hashLog + 3) bytes of a dictionary. */
    private static final int INDEXED_BYTES_PER_HASH_LOG = 3;

    private DocCodec() {}

    public static byte[] full(byte[] raw) {
        try (ZstdCompressCtx context = new ZstdCompressCtx()) {
            return context.setLevel(LEVEL).compress(raw);
        }
    }

    /** Encodes {@code target} so that it can be rebuilt from {@code base}. */
    public static byte[] delta(byte[] base, byte[] target) {
        try (ZstdCompressCtx context = new ZstdCompressCtx()) {
            context.setLevel(LEVEL)
                    .setWindowLog(Math.clamp(ceilLog2(base.length + target.length), MIN_WINDOW_LOG, MAX_WINDOW_LOG))
                    .setHashLog(Math.max(DEFAULT_HASH_LOG, ceilLog2(base.length) - INDEXED_BYTES_PER_HASH_LOG))
                    .loadDict(base, ZstdDictContentType.RAW_CONTENT);
            return context.compress(target);
        }
    }

    public static byte[] expandFull(byte[] frame, int size) {
        try (ZstdDecompressCtx context = new ZstdDecompressCtx()) {
            return expand(context, frame, size);
        }
    }

    public static byte[] expandDelta(byte[] base, byte[] frame, int size) {
        try (ZstdDecompressCtx context = new ZstdDecompressCtx()) {
            return expand(context.loadDict(base, ZstdDictContentType.RAW_CONTENT), frame, size);
        }
    }

    private static byte[] expand(ZstdDecompressCtx context, byte[] frame, int size) {
        byte[] raw;
        try {
            raw = context.decompress(frame, size);
        } catch (ZstdException e) {
            throw new CorruptedVersionException("stored document cannot be decompressed", e);
        }
        if (raw.length != size) {
            throw new CorruptedVersionException("stored document has " + raw.length + " bytes instead of " + size);
        }
        return raw;
    }

    private static int ceilLog2(int value) {
        return value <= 1 ? 0 : Integer.SIZE - Integer.numberOfLeadingZeros(value - 1);
    }
}
