package io.github.colamong.naite.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

import io.github.colamong.naite.CorruptedVersionException;
import io.github.colamong.naite.NewerFormatException;
import io.github.colamong.naite.internal.UndoPayload.Entry;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;

class UndoPayloadTest {

    private static final List<Entry> ENTRIES = List.of(
            new Entry.Delta(3, 200, new byte[] {1, 2, 3}),
            new Entry.Full(7, "가.md", 0, new byte[0]),
            new Entry.Absent(300));

    @Test
    void roundTrips() {
        assertThat(UndoPayload.decode(UndoPayload.encode(ENTRIES))).usingRecursiveComparison().isEqualTo(ENTRIES);
        assertThat(UndoPayload.decode(UndoPayload.encode(List.of()))).isEmpty();
    }

    @Test
    void layoutIsFixed() {
        assertThat(UndoPayload.encode(ENTRIES)).containsExactly(
                1, 3, // format, count
                1, 3, 0xC8, 0x01, 3, 1, 2, 3, // DELTA id=3 size=200
                2, 7, 6, 0xEA, 0xB0, 0x80, '.', 'm', 'd', 0, 0, // FULL id=7
                3, 0xAC, 0x02); // ABSENT id=300
    }

    @Test
    void saysThatANewerNaiteWroteAHigherFormat() {
        byte[] payload = UndoPayload.encode(ENTRIES);
        for (byte format : new byte[] {2, 127}) {
            payload[0] = format;
            assertThatExceptionOfType(NewerFormatException.class)
                    .isThrownBy(() -> UndoPayload.decode(payload))
                    .withMessageContaining("format " + format);
        }
    }

    @Test
    void rejectsFormatsThatNoVersionWrites() {
        byte[] payload = UndoPayload.encode(ENTRIES);
        for (byte format : new byte[] {0, -1, -128}) {
            payload[0] = format;
            assertCorrupted(payload);
        }
    }

    @Test
    void rejectsTruncatedAndTrailingBytes() {
        byte[] payload = UndoPayload.encode(ENTRIES);
        for (int length = 0; length < payload.length; length++) {
            assertCorrupted(Arrays.copyOf(payload, length));
        }
        assertCorrupted(Arrays.copyOf(payload, payload.length + 1));
    }

    @Test
    void rejectsSizesBeyondTheLimitsBeforeAllocating() {
        assertCorrupted(bytes(1, 1, 1, 3, 0x81, 0x80, 0x80, 0x08, 0)); // size 16 MiB + 1
        assertCorrupted(bytes(1, 1, 1, 3, 1, 0xFF, 0xFF, 0xFF, 0xFF, 0x07)); // frame of 2 GiB
        assertCorrupted(bytes(1, 0xFF, 0xFF, 0xFF, 0xFF, 0x07)); // 2 billion entries
        assertCorrupted(bytes(1, 1, 3, 0xFF, 0xFF, 0xFF, 0xFF, 0xFF, 0x01)); // integer overflow
    }

    /** Bytes written by 0.1. They must stay readable forever; never regenerate this file. */
    @Test
    void readsGoldenFile() throws IOException {
        byte[] payload;
        try (InputStream in = getClass().getResourceAsStream("/golden/undo-v1.bin")) {
            payload = in.readAllBytes();
        }
        List<Entry> entries = UndoPayload.decode(payload);

        Entry.Delta delta = (Entry.Delta) entries.get(0);
        Entry.Full full = (Entry.Full) entries.get(1);
        byte[] newer = "첫 줄\n고친 둘째 줄\n셋째 줄\n".getBytes(StandardCharsets.UTF_8);
        assertThat(delta.id()).isEqualTo(1);
        assertThat(new DocCodec().expandDelta(newer, delta.frame(), delta.size())).asString(StandardCharsets.UTF_8)
                .isEqualTo("첫 줄\n둘째 줄\n셋째 줄\n");
        assertThat(full.key()).isEqualTo("지운 문서.md");
        assertThat(new DocCodec().expandFull(full.frame(), full.size())).asString(StandardCharsets.UTF_8)
                .isEqualTo("지워진 내용\n");
        assertThat(entries.get(2)).isEqualTo(new Entry.Absent(200));
    }

    private static void assertCorrupted(byte[] payload) {
        assertThatExceptionOfType(CorruptedVersionException.class).isThrownBy(() -> UndoPayload.decode(payload));
    }

    private static byte[] bytes(int... values) {
        byte[] bytes = new byte[values.length];
        for (int i = 0; i < values.length; i++) {
            bytes[i] = (byte) values[i];
        }
        return bytes;
    }
}
