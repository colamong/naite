package io.github.colamong.naite.internal;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.junit.jupiter.api.Assertions.assertTimeout;

import io.github.colamong.naite.Changes;
import io.github.colamong.naite.CorruptedVersionException;
import io.github.colamong.naite.Naite;
import io.github.colamong.naite.memory.InMemoryStorage;
import io.github.colamong.naite.spi.ContentHint;
import io.github.colamong.naite.spi.Head;
import io.github.colamong.naite.spi.HeadContent;
import io.github.colamong.naite.spi.HeadDoc;
import io.github.colamong.naite.spi.HeadUpdate;
import io.github.colamong.naite.spi.HistoryRow;
import io.github.colamong.naite.spi.StoredVersion;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.function.UnaryOperator;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.LongStream;
import org.junit.jupiter.api.Test;

class VersionWriterTest {

    private static final String BUNDLE = "b";

    private final InMemoryStorage storage = new InMemoryStorage();
    private final Naite naite = Naite.using(storage).build();

    /** The bundle is locked meanwhile. Comparing every document with every other one would take many seconds here. */
    @Test
    void renamesManyDocumentsInTimeThatGrowsWithTheirNumber() {
        int count = 150_000;
        naite.save(BUNDLE, 0, documents("old-", count));

        assertTimeout(Duration.ofSeconds(5), () -> naite.save(BUNDLE, 1, documents("new-", count)));

        assertThat(naite.latest(BUNDLE).orElseThrow().documents()).hasSize(count).containsKey("new-0");
    }

    private static Map<String, String> documents(String prefix, int count) {
        return IntStream.range(0, count).boxed().collect(Collectors.toMap(i -> prefix + i, i -> ""));
    }

    @Test
    void writesAKeyframeAfter128Deltas() {
        String text = new String(DocCodecTest.prose(50_000), UTF_8);
        for (long version = 0; version < 260; version++) {
            naite.save(BUNDLE, version, Map.of("large", text, "small", "x".repeat(1000) + version));
        }

        assertThat(keyframes(260)).containsExactly(129L, 258L);
    }

    @Test
    void writesAKeyframeSoonerWhenEveryStepExpandsTheWholeBundle() {
        String text = new String(DocCodecTest.prose(50_000), UTF_8);
        for (long version = 0; version < 80; version++) {
            naite.save(BUNDLE, version, Map.of("a", text + version));
        }

        assertThat(keyframes(80)).containsExactly(37L, 74L);
    }

    @Test
    void writesAKeyframeWhenDeltasOutgrowTheLatestVersion() {
        for (int version = 0; version < 10; version++) {
            byte[] unrelated = DocCodecTest.prose(4000 + version);
            for (int i = 0; i < unrelated.length; i++) {
                unrelated[i] = (byte) ('a' + (unrelated[i] * 31 + i * (version + 7)) % 26);
            }
            naite.save(BUNDLE, version, Map.of("a", new String(unrelated, UTF_8)));
        }

        assertThat(keyframes(10)).hasSizeBetween(3, 6);
    }

    @Test
    void readsNothingNewerThanTheKeyframe() {
        for (long version = 0; version < 140; version++) {
            naite.save(BUNDLE, version, Map.of("a", "x".repeat(20_000) + version));
        }
        long keyframe = keyframes(140).getFirst();

        StoredVersion stored =
                storage.load(BUNDLE, OptionalLong.of(keyframe - 1)).orElseThrow();
        assertThat(stored.headDocs()).isEmpty();
        assertThat(stored.rows()).extracting(HistoryRow::version).containsExactly(keyframe, keyframe - 1);
    }

    @Test
    void keepsTheWholeDocumentWhenADeltaWouldBeLarger() {
        naite.save(BUNDLE, 0, Map.of("a", "짧은 글"));
        naite.save(BUNDLE, 1, Map.of("a", "completely different"));

        HistoryRow row = storage.load(BUNDLE, OptionalLong.of(1)).orElseThrow().rows().getFirst();
        assertThat(row.keyframe()).isFalse();
        assertThat(UndoPayload.decode(row.payload())).singleElement().isInstanceOf(UndoPayload.Entry.Full.class);
    }

    @Test
    void refusesToCopyDamagedContentIntoAKeyframe() {
        for (long version = 0; version < 129; version++) {
            naite.save(BUNDLE, version, Map.of("a", "x".repeat(1000) + version, "untouched", "y".repeat(1000)));
        }
        byte[] damaged = new DocCodec().full("y".repeat(999).concat("!").getBytes(UTF_8));
        damage("untouched", content -> new HeadContent(content.doc(), damaged));

        assertThatExceptionOfType(CorruptedVersionException.class)
                .isThrownBy(() -> naite.save(BUNDLE, 129, Map.of("a", "z", "untouched", "y".repeat(1000))));
        assertThat(storage.versions(BUNDLE, Long.MAX_VALUE, 1).getFirst().version()).isEqualTo(129);
    }

    @Test
    void refusesToBuildOnDamagedKeysAndHashes() {
        naite.save(BUNDLE, 0, Map.of("a", "one", "untouched", "same"));
        damage("untouched", content -> {
            HeadDoc doc = content.doc();
            return new HeadContent(
                    new HeadDoc(doc.id(), "renamed", doc.hash(), doc.size(), doc.storedSize()), content.content());
        });

        assertThatExceptionOfType(CorruptedVersionException.class)
                .isThrownBy(() -> naite.save(
                        BUNDLE, 1, Changes.builder().put("a", "two").build()));
        assertThat(storage.versions(BUNDLE, Long.MAX_VALUE, 1).getFirst().version()).isEqualTo(1);
    }

    @Test
    void doesNotBlameTheCallerForDamagedSizes() {
        naite.save(BUNDLE, 0, Map.of("a", "one", "untouched", "same"));
        for (int size : new int[] {-1, Integer.MAX_VALUE}) {
            damage("untouched", content -> {
                HeadDoc doc = content.doc();
                return new HeadContent(
                        new HeadDoc(doc.id(), doc.key(), doc.hash(), size, doc.storedSize()), content.content());
            });

            assertThatExceptionOfType(CorruptedVersionException.class)
                    .isThrownBy(() -> naite.save(
                            BUNDLE, 1, Changes.builder().put("a", "two").build()));
        }
    }

    /** Only one of them would be updated or removed. */
    @Test
    void refusesTwoDocumentsWithTheSameKey() {
        naite.save(BUNDLE, 0, Map.of("a", "one"));
        naite.save(BUNDLE, 1, Map.of("a", "one", "b", "one"));
        damage("b", content -> {
            HeadDoc doc = content.doc();
            return new HeadContent(
                    new HeadDoc(doc.id(), "a", doc.hash(), doc.size(), doc.storedSize()), content.content());
        });

        assertThatExceptionOfType(CorruptedVersionException.class)
                .isThrownBy(() -> naite.save(BUNDLE, 2, Map.of("a", "two")))
                .withMessageContaining("same key");
    }

    @Test
    void refusesDocumentNumbersThatWereNeverGivenOut() {
        naite.save(BUNDLE, 0, Map.of("a", "one"));
        damage("a", content -> {
            HeadDoc doc = content.doc();
            return new HeadContent(
                    new HeadDoc(2, doc.key(), doc.hash(), doc.size(), doc.storedSize()), content.content());
        });

        assertThatExceptionOfType(CorruptedVersionException.class)
                .isThrownBy(() -> naite.save(
                        BUNDLE, 1, Changes.builder().put("b", "two").build()));
    }

    private void damage(String key, UnaryOperator<HeadContent> change) {
        StoredVersion latest = storage.load(BUNDLE, OptionalLong.empty()).orElseThrow();
        HeadContent victim = latest.headDocs().stream()
                .filter(content -> content.doc().key().equals(key))
                .findFirst()
                .orElseThrow();
        storage.write(BUNDLE, latest.head().version(), new ContentHint(Map.of(), false), session -> {
            Head head = session.head();
            HeadContent changed = change.apply(victim);
            List<Integer> replaced = changed.doc().id() == victim.doc().id() ? List.of() : List.of(victim.doc().id());
            HeadUpdate update = new HeadUpdate(head, List.of(), List.of(changed), replaced, Optional.empty());
            session.apply(update, Optional.empty());
            return null;
        });
    }

    private List<Long> keyframes(long latest) {
        return LongStream.range(1, latest)
                .filter(version -> {
                    List<HistoryRow> rows = storage.load(BUNDLE, OptionalLong.of(version)).orElseThrow().rows();
                    return rows.getLast().keyframe();
                })
                .boxed()
                .toList();
    }
}
