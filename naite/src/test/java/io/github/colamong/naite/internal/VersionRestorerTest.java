package io.github.colamong.naite.internal;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

import io.github.colamong.naite.Commit;
import io.github.colamong.naite.CorruptedVersionException;
import io.github.colamong.naite.spi.Head;
import io.github.colamong.naite.spi.HeadContent;
import io.github.colamong.naite.spi.HeadDoc;
import io.github.colamong.naite.spi.HistoryRow;
import io.github.colamong.naite.spi.StoredVersion;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;

class VersionRestorerTest {

    private static final byte[] LATEST = "latest".getBytes(UTF_8);

    @Test
    void refusesALatestVersionThatDoesNotMatchItsHash() {
        assertCorrupted(new StoredVersion(head("other"), List.of(content()), List.of()));
    }

    @Test
    void refusesAnOldVersionThatDoesNotMatchItsHash() {
        byte[] nothingChanged = UndoPayload.encode(List.of());
        assertCorrupted(new StoredVersion(
                head("latest"), List.of(content()), List.of(row(stateHash("other"), nothingChanged))));
    }

    @Test
    void refusesRowsAboutUnknownDocuments() {
        for (UndoPayload.Entry entry :
                List.of(new UndoPayload.Entry.Absent(9), new UndoPayload.Entry.Delta(9, 1, new byte[1]))) {
            assertCorrupted(new StoredVersion(
                    head("latest"),
                    List.of(content()),
                    List.of(row(stateHash("latest"), UndoPayload.encode(List.of(entry))))));
        }
    }

    @Test
    void refusesContentOfTheWrongSize() {
        HeadContent right = content();
        for (int size : new int[] {-1, LATEST.length - 1, LATEST.length + 1, Integer.MAX_VALUE}) {
            HeadDoc doc = new HeadDoc(1, "a", right.doc().hash(), size, right.content().length);
            assertCorrupted(new StoredVersion(
                    head("latest"), List.of(new HeadContent(doc, right.content())), List.of()));
        }
    }

    @Test
    void refusesMoreTextThanABundleCanHold() {
        byte[] frame = new DocCodec().full(new byte[Limits.MAX_DOCUMENT_BYTES]);
        List<HeadContent> docs = IntStream.rangeClosed(1, 5)
                .mapToObj(id -> new HeadContent(
                        new HeadDoc(id, "doc-" + id, new byte[32], Limits.MAX_DOCUMENT_BYTES, frame.length), frame))
                .toList();

        assertThatExceptionOfType(CorruptedVersionException.class)
                .isThrownBy(() -> VersionRestorer.restore(new StoredVersion(head("latest"), docs, List.of())))
                .withMessageContaining("longer than");
    }

    @Test
    void refusesTwoDocumentsWithTheSameKey() {
        HeadContent right = content();
        HeadDoc twin = new HeadDoc(0, "a", right.doc().hash(), LATEST.length, right.content().length);

        assertCorrupted(new StoredVersion(
                head("latest"), List.of(new HeadContent(twin, right.content()), right), List.of()));
    }

    @Test
    void refusesAHistoryWithAMissingRow() {
        byte[] nothingChanged = UndoPayload.encode(List.of());
        Head third = new Head(3, Instant.EPOCH, stateHash("latest"), Commit.none(), 2, 2, 4);

        assertCorrupted(new StoredVersion(
                third, List.of(content()), List.of(row(stateHash("latest"), nothingChanged))));
    }

    @Test
    void checksBothVersionsOfAComparison() {
        byte[] nothingChanged = UndoPayload.encode(List.of());
        StoredVersion wrongNewer = new StoredVersion(
                head("other"), List.of(content()), List.of(row(stateHash("latest"), nothingChanged)));
        StoredVersion wrongOlder = new StoredVersion(
                head("latest"), List.of(content()), List.of(row(stateHash("other"), nothingChanged)));

        assertThat(VersionRestorer.restore(wrongNewer, 1)).containsOnlyKeys(1L);
        assertThatExceptionOfType(CorruptedVersionException.class)
                .isThrownBy(() -> VersionRestorer.restore(wrongNewer, 2));
        assertThatExceptionOfType(CorruptedVersionException.class)
                .isThrownBy(() -> VersionRestorer.restore(wrongOlder, 2));
    }

    private static void assertCorrupted(StoredVersion stored) {
        assertThatExceptionOfType(CorruptedVersionException.class).isThrownBy(() -> VersionRestorer.restore(stored));
    }

    private static HeadContent content() {
        byte[] frame = new DocCodec().full(LATEST);
        return new HeadContent(new HeadDoc(1, "a", Hashes.document(LATEST), LATEST.length, frame.length), frame);
    }

    private static Head head(String text) {
        return new Head(2, Instant.EPOCH, stateHash(text), Commit.none(), 2, 1, 2);
    }

    private static HistoryRow row(byte[] stateHash, byte[] payload) {
        return new HistoryRow(1, Instant.EPOCH, stateHash, Commit.none(), false, payload);
    }

    private static byte[] stateHash(String text) {
        return Hashes.state(Map.of("a", Hashes.document(text.getBytes(UTF_8))));
    }
}
