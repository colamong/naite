package io.github.colamong.naite.internal;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.colamong.naite.BundleDiff;
import io.github.colamong.naite.DocumentChange.Added;
import io.github.colamong.naite.DocumentChange.Modified;
import io.github.colamong.naite.DocumentChange.Removed;
import io.github.colamong.naite.LineChange;
import io.github.colamong.naite.Naite;
import io.github.colamong.naite.LineChange.Type;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.TreeMap;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

class DifferTest {

    private static final Naite NAITE = Naite.inMemory().build();

    private static List<LineChange> lines(String before, String after) {
        return new Modified(before, after).lines();
    }

    @Test
    void namesTheChangedLines() {
        assertThat(lines("a\nb\nc", "a\nB\nc"))
                .containsExactly(new LineChange(Type.REPLACE, 2, List.of("b\n"), 2, List.of("B\n")));
        assertThat(lines("a\nc\n", "a\nb\nc\n"))
                .containsExactly(new LineChange(Type.INSERT, 2, List.of(), 2, List.of("b\n")));
        assertThat(lines("a\nb\nc\n", "a\nc\n"))
                .containsExactly(new LineChange(Type.DELETE, 2, List.of("b\n"), 2, List.of()));
        assertThat(lines("", "a")).containsExactly(new LineChange(Type.INSERT, 1, List.of(), 1, List.of("a")));
    }

    @Test
    void seesLineEndings() {
        assertThat(lines("a\r\nb", "a\nb"))
                .containsExactly(new LineChange(Type.REPLACE, 1, List.of("a\r\n"), 1, List.of("a\n")));
        assertThat(lines("a", "a\n"))
                .containsExactly(new LineChange(Type.REPLACE, 1, List.of("a"), 1, List.of("a\n")));
    }

    @Test
    void changesTurnTheOldTextIntoTheNewOne() {
        Random random = new Random(7);
        for (int i = 0; i < 2000; i++) {
            String before = randomText(random);
            String after = randomText(random);
            assertThat(replay(before, lines(before, after))).as("round %d", i).isEqualTo(after);
        }
    }

    @Test
    void pairsARepeatedLineWithTheSharedEnd() {
        assertThat(lines("x\na\nx\n", "b\nx\n"))
                .containsExactly(new LineChange(Type.REPLACE, 1, List.of("x\n", "a\n"), 1, List.of("b\n")));
    }

    /** Lines that repeat can be paired in several ways. The changes must stay between what both texts share. */
    @Test
    void changesNothingThatBothTextsStartOrEndWith() {
        Random random = new Random(7);
        for (int i = 0; i < 2000; i++) {
            List<String> before = repeatedLines(random);
            List<String> after = repeatedLines(random);
            int most = Math.min(before.size(), after.size());
            int start = 0;
            while (start < most && before.get(start).equals(after.get(start))) {
                start++;
            }
            int end = 0;
            while (end < most - start && before.reversed().get(end).equals(after.reversed().get(end))) {
                end++;
            }
            List<LineChange> changes = lines(String.join("", before), String.join("", after));
            if (!changes.isEmpty()) {
                LineChange last = changes.getLast();
                assertThat(changes.getFirst().beforeLine()).as("round %d", i).isGreaterThan(start);
                assertThat(last.beforeLine() - 1 + last.before().size())
                        .as("round %d", i)
                        .isLessThanOrEqualTo(before.size() - end);
            }
        }
    }

    private static List<String> repeatedLines(Random random) {
        return random.ints(random.nextInt(9), 0, 3).mapToObj(line -> line + "\n").toList();
    }

    private static String replay(String before, List<LineChange> changes) {
        List<String> old = before.isEmpty() ? List.of() : List.of(before.split("(?<=\n)"));
        StringBuilder text = new StringBuilder();
        int next = 0;
        int written = 0;
        for (LineChange change : changes) {
            old.subList(next, change.beforeLine() - 1).forEach(text::append);
            written += change.beforeLine() - 1 - next;
            next = change.beforeLine() - 1 + change.before().size();
            assertThat(old.subList(change.beforeLine() - 1, next)).isEqualTo(change.before());
            assertThat(change.afterLine()).isEqualTo(written + 1);
            change.after().forEach(text::append);
            written += change.after().size();
        }
        old.subList(next, old.size()).forEach(text::append);
        return text.toString();
    }

    @Test
    @Timeout(5)
    void comparesLargeDocumentsWithNothingInCommon() {
        assertThat(lines(numbered("before", 100_000), numbered("after", 100_000))).hasSize(1);
    }

    @Test
    @Timeout(5)
    void comparesLargeDocumentsInAnotherOrder() {
        List<String> lines = new ArrayList<>(List.of(numbered("line", 100_000).split("(?<=\n)")));
        String before = String.join("", lines);
        Collections.shuffle(lines, new Random(5));
        String after = String.join("", lines);

        assertThat(replay(before, lines(before, after))).isEqualTo(after);
    }

    @Test
    @Timeout(5)
    void comparesLargeDocumentsThatRepeatFewLines() {
        String before = repeated(new Random(1), 100_000);
        String after = repeated(new Random(2), 100_000);

        assertThat(replay(before, lines(before, after))).isEqualTo(after);
    }

    @Test
    void findsTwoEditsInALargeDocumentThatRepeatsFewLines() {
        List<String> lines = new ArrayList<>(List.of(repeated(new Random(1), 100_000).split("(?<=\n)")));
        String before = String.join("", lines);
        lines.set(10, "first edit\n");
        lines.set(99_990, "second edit\n");

        assertThat(lines(before, String.join("", lines)))
                .extracting(LineChange::beforeLine)
                .containsExactly(11, 99_991);
    }

    private static String repeated(Random random, int count) {
        return random.ints(count, 0, 50).mapToObj(i -> "line " + i + "\n").collect(Collectors.joining());
    }

    @Test
    void sortsDocumentsByTheirUtf8Bytes() {
        BundleDiff diff = NAITE.diff(
                Map.of("same", "s", "removed", "r", "\uFF5Emodified", "1"),
                Map.of("same", "s", "😀added", "a", "\uFF5Emodified", "2"));

        assertThat(diff.changes())
                .containsExactly(
                        Map.entry("removed", new Removed("r")),
                        Map.entry("\uFF5Emodified", new Modified("1", "2")),
                        Map.entry("😀added", new Added("a")));
        assertThat(NAITE.diff(Map.of("a", "1"), Map.of("a", "1")).changes()).isEmpty();
        assertThat(NAITE.diff(Map.of("a", "1"), Map.of("a", "1")).toUnifiedDiff()).isEmpty();
    }

    @Test
    void writesAUnifiedDiff() {
        String before = IntStream.rangeClosed(1, 20).mapToObj(i -> i + "\n").collect(Collectors.joining());
        String after = before.replace("5\n6", "five\n6").replace("20\n", "20");
        Map<String, String> ten = Map.of("a.md", "1\n2\n3\n4\n5\n6\n7\n8\n9\n10");
        Map<String, String> edited = Map.of("a.md", "1\n2\n3\n4\nfive\n6\n7\n8\n9\n10");
        assertThat(NAITE.diff(ten, edited).toUnifiedDiff())
                .isEqualTo("""
                        diff --git a/a.md b/a.md
                        --- a/a.md
                        +++ b/a.md
                        @@ -2,7 +2,7 @@
                         2
                         3
                         4
                        -5
                        +five
                         6
                         7
                         8
                        """);
        assertThat(NAITE.diff(Map.of("a", before), Map.of("a", after)).toUnifiedDiff())
                .contains("@@ -2,7 +2,7 @@\n", "@@ -17,4 +17,4 @@\n")
                .endsWith("-20\n+20\n\\ No newline at end of file\n");
    }

    @Test
    void gitAppliesTheUnifiedDiff(@TempDir Path directory) throws Exception {
        Map<String, String> before = new TreeMap<>(Map.of(
                "한글 문서.md", "가\n나\n다\n",
                "with space.md", "a",
                "quote\"and\\slash.md", "a\r\nb\r\n",
                "tab\there.md", "a\n",
                "emptied", "text\n",
                "filled", "",
                "removed empty", "",
                "dir/😀.md", "one\ntwo",
                "removed.md", "gone\nwithout newline"));
        Map<String, String> after = new TreeMap<>(Map.of(
                "한글 문서.md", "가\n나나\n다\n",
                "with space.md", "a\n",
                "quote\"and\\slash.md", "a\nb\r\n",
                "tab\there.md", "b\n",
                "emptied", "",
                "filled", "text",
                "added empty", "",
                "dir/😀.md", "one\ntwo\nthree",
                "new/added file.md", "new\n\n"));
        Random random = new Random(11);
        for (int i = 0; i < 300; i++) {
            before.put("random/" + i, randomText(random));
            after.put("random/" + i, randomText(random));
        }
        for (Map.Entry<String, String> document : before.entrySet()) {
            Path file = directory.resolve(document.getKey());
            Files.createDirectories(file.getParent());
            Files.writeString(file, document.getValue());
        }
        Path patch = Files.createTempFile("naite", ".patch");
        Files.writeString(patch, NAITE.diff(before, after).toUnifiedDiff());

        Process git = new ProcessBuilder("git", "apply", "--whitespace=nowarn", patch.toString())
                .directory(directory.toFile())
                .redirectErrorStream(true)
                .start();
        String output = new String(git.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        Files.delete(patch);

        assertThat(git.waitFor()).as(output).isZero();
        assertThat(read(directory)).isEqualTo(after);
    }

    private static Map<String, String> read(Path directory) throws IOException {
        Map<String, String> documents = new TreeMap<>();
        try (Stream<Path> files = Files.walk(directory)) {
            for (Path file : files.filter(Files::isRegularFile).toList()) {
                documents.put(directory.relativize(file).toString(), Files.readString(file));
            }
        }
        return documents;
    }

    @Test
    void writesNamesTheWayGitDoes() {
        assertThat(NAITE.diff(Map.of("e mpty", ""), Map.of("e mpty", "text", "c\u0001d\n", "x\n"))
                        .toUnifiedDiff())
                .isEqualTo("""
                        diff --git "a/c\\001d\\n" "b/c\\001d\\n"
                        new file mode 100644
                        --- /dev/null
                        +++ "b/c\\001d\\n"
                        @@ -0,0 +1 @@
                        +x
                        diff --git a/e mpty b/e mpty
                        --- a/e mpty\t
                        +++ b/e mpty\t
                        @@ -0,0 +1 @@
                        +text
                        \\ No newline at end of file
                        """);
    }

    private static String numbered(String word, int count) {
        return IntStream.range(0, count).mapToObj(i -> word + i + "\n").collect(Collectors.joining());
    }

    /** Few distinct lines, so that matches, repeats and moves are common. */
    private static String randomText(Random random) {
        List<String> lines = new ArrayList<>();
        int count = random.nextInt(30);
        for (int i = 0; i < count; i++) {
            lines.add("줄 " + random.nextInt(8) + (random.nextInt(10) == 0 ? "\r\n" : "\n"));
        }
        return String.join("", lines) + (random.nextBoolean() ? "" : "끝" + random.nextInt(2));
    }
}
