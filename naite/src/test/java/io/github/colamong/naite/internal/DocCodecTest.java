package io.github.colamong.naite.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

import io.github.colamong.naite.CorruptedVersionException;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Random;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class DocCodecTest {

    private static final int MIB = 1024 * 1024;

    @ParameterizedTest
    @ValueSource(ints = {1024, 40 * 1024, MIB, 4 * MIB, 16 * MIB - 30})
    void smallEditMakesSmallDelta(int size) {
        byte[] before = prose(size);
        byte[] after = insert(before, size / 10, "thirty bytes of a small edit..".getBytes(StandardCharsets.UTF_8));

        byte[] delta = DocCodec.delta(after, before);

        assertThat(DocCodec.expandDelta(after, delta, before.length)).isEqualTo(before);
        assertThat(delta.length).isLessThanOrEqualTo(Math.max(200, DocCodec.full(before).length / 100));
    }

    @Test
    void fullRoundTrips() {
        for (byte[] raw : new byte[][] {{}, {0}, prose(5000)}) {
            assertThat(DocCodec.expandFull(DocCodec.full(raw), raw.length)).isEqualTo(raw);
        }
    }

    @Test
    void deltaRoundTripsWithEmptySides() {
        byte[] text = prose(100);
        assertThat(DocCodec.expandDelta(text, DocCodec.delta(text, new byte[0]), 0)).isEmpty();
        assertThat(DocCodec.expandDelta(new byte[0], DocCodec.delta(new byte[0], text), 100)).isEqualTo(text);
    }

    /** Text cannot start with these bytes, but the codec must not depend on that. */
    @Test
    void treatsBaseThatLooksLikeZstdDictionaryAsPlainContent() {
        byte[] base = prose(1000);
        System.arraycopy(new byte[] {0x37, (byte) 0xA4, 0x30, (byte) 0xEC}, 0, base, 0, 4);
        byte[] target = insert(base, 500, new byte[] {1, 2, 3});

        assertThat(DocCodec.expandDelta(base, DocCodec.delta(base, target), target.length)).isEqualTo(target);
    }

    @Test
    void reportsDamageAsCorruption() {
        byte[] raw = prose(1000);
        byte[] frame = DocCodec.full(raw);

        assertThatExceptionOfType(CorruptedVersionException.class).isThrownBy(() -> DocCodec.expandFull(frame, 999));
        assertThatExceptionOfType(CorruptedVersionException.class).isThrownBy(() -> DocCodec.expandFull(frame, 1001));
        assertThatExceptionOfType(CorruptedVersionException.class)
                .isThrownBy(() -> DocCodec.expandFull(Arrays.copyOf(frame, frame.length / 2), 1000));
        assertThatExceptionOfType(CorruptedVersionException.class).isThrownBy(() -> DocCodec.expandFull(raw, 1000));
    }

    /** Pseudo-random words, so the text compresses like prose and not like a repeated pattern. */
    static byte[] prose(int size) {
        Random random = new Random(42);
        ByteArrayOutputStream out = new ByteArrayOutputStream(size + 16);
        while (out.size() < size) {
            int letters = 2 + random.nextInt(8);
            for (int i = 0; i < letters; i++) {
                out.write('a' + random.nextInt(26));
            }
            out.write(random.nextInt(12) == 0 ? '\n' : ' ');
        }
        return Arrays.copyOf(out.toByteArray(), size);
    }

    static byte[] insert(byte[] base, int position, byte[] inserted) {
        byte[] result = new byte[base.length + inserted.length];
        System.arraycopy(base, 0, result, 0, position);
        System.arraycopy(inserted, 0, result, position, inserted.length);
        System.arraycopy(base, position, result, position + inserted.length, base.length - position);
        return result;
    }
}
