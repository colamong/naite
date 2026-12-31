package io.github.colamong.naite.jdbc;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

import io.github.colamong.naite.BlamedLine;
import io.github.colamong.naite.Changes;
import io.github.colamong.naite.Commit;
import io.github.colamong.naite.DocumentModel;
import io.github.colamong.naite.Naite;
import io.github.colamong.naite.Snapshot;
import io.github.colamong.naite.TestDatabase;
import io.github.colamong.naite.VersionInfo;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.NavigableMap;
import java.util.TreeMap;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

/**
 * Rows written by version 0.1.0 stay readable. Never record {@code format-v1.sql} again: a failure here means that
 * existing databases cannot be read.
 */
class FormatV1Test {

    @RegisterExtension
    static final TestDatabase DATABASE = new TestDatabase();

    private static final String BUNDLE = "안내서";
    private static final Instant FIRST = Instant.parse("2026-12-26T00:00:00.123456Z");
    private static final int VERSIONS = 8;

    @Test
    void readsAndContinuesAHistoryOfVersion1() throws SQLException {
        DATABASE.execute(resource("format-v1.sql"));
        Naite naite = Naite.jdbc(DATABASE.dataSource()).build();

        assertReadable(naite, VERSIONS);
        assertThat(naite.versions(BUNDLE)).hasSize(VERSIONS);
        assertDocumentHistories(naite);

        naite.save(BUNDLE, VERSIONS, Changes.builder().put("intro.md", "next").build());
        assertReadable(naite, VERSIONS);
        assertThat(naite.latest(BUNDLE).orElseThrow().documents()).containsEntry("intro.md", "next");
    }

    private static void assertReadable(Naite naite, int versions) {
        for (int version = 1; version <= versions; version++) {
            Snapshot snapshot = naite.read(BUNDLE, version);
            assertThat(snapshot.documents()).isEqualTo(states().get(version - 1));
            assertThat(snapshot.createdAt()).isEqualTo(FIRST.plusSeconds(version - 1));
            assertThat(snapshot.author()).isEqualTo(commit(version).author());
            assertThat(snapshot.message()).isEqualTo(commit(version).message());
        }
    }

    private static void assertDocumentHistories(Naite naite) {
        NavigableMap<Long, Map<String, String>> model = new TreeMap<>();
        states().forEach(state -> model.put(model.size() + 1L, state));
        model.forEach((version, state) -> state.keySet().forEach(key -> {
            assertThat(naite.versions(BUNDLE, key, version, VERSIONS))
                    .extracting(VersionInfo::version)
                    .isEqualTo(DocumentModel.changes(model.headMap(version, true), key));
            assertThat(naite.blame(BUNDLE, key, version))
                    .extracting(BlamedLine::text, line -> line.changedIn().map(VersionInfo::version))
                    .containsExactlyElementsOf(DocumentModel.blame(model, key, version).stream()
                            .map(line -> tuple(line.text(), line.version()))
                            .toList());
        }));
    }

    /** Covers whole documents, deltas, added and removed documents, and a keyframe. */
    static List<Map<String, String>> states() {
        List<Map<String, String>> states = new ArrayList<>();
        Map<String, String> state = new TreeMap<>();
        state.put("intro.md", "# 소개\n짧은 문서\r\n\0😀");
        state.put("long.md", lines(400, "처음"));
        states.add(new TreeMap<>(state));
        state.put("long.md", lines(400, "처음") + "한 줄 추가\n");
        states.add(new TreeMap<>(state));
        state.put("새 문서.md", lines(20, "추가"));
        states.add(new TreeMap<>(state));
        state.put("intro.md", "");
        states.add(new TreeMap<>(state));
        state.remove("새 문서.md");
        states.add(new TreeMap<>(state));
        for (int i = states.size(); i < VERSIONS; i++) {
            state.put("long.md", lines(400, "전부 바뀜 " + i * 7919));
            states.add(new TreeMap<>(state));
        }
        return states;
    }

    static Commit commit(int version) {
        return version % 2 == 0 ? Commit.none() : Commit.by("작성자").message("버전 " + version);
    }

    private static String lines(int count, String text) {
        StringBuilder lines = new StringBuilder();
        for (int i = 0; i < count; i++) {
            int noise = (i * 31 + text.length()) * 0x9E3779B1;
            lines.append(text).append(' ').append(Integer.toHexString(noise)).append('\n');
        }
        return lines.toString();
    }

    private static String resource(String name) {
        try (InputStream in = FormatV1Test.class.getResourceAsStream(name)) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new AssertionError(e);
        }
    }
}
