package io.github.colamong.naite.internal;

import io.github.colamong.naite.DocumentChange;
import io.github.colamong.naite.LineChange;
import java.util.List;
import java.util.Map;

/** Writes changes in the format of {@code git diff}. */
public final class UnifiedDiff {

    private static final int CONTEXT = 3;
    private static final String NO_FILE = "/dev/null";

    private final StringBuilder out = new StringBuilder();
    private final long allLines;

    private UnifiedDiff(long allLines) {
        this.allLines = allLines;
    }

    public static String of(Map<String, DocumentChange> changes) {
        UnifiedDiff diff = new UnifiedDiff(
                changes.values().stream().mapToLong(UnifiedDiff::linesToCompare).sum());
        changes.forEach(diff::document);
        return diff.out.toString();
    }

    private static long linesToCompare(DocumentChange change) {
        return change instanceof DocumentChange.Modified(String before, String after)
                ? Differ.countLines(before) + Differ.countLines(after)
                : 0;
    }

    private void document(String key, DocumentChange change) {
        String before = name("a/" + key);
        String after = name("b/" + key);
        out.append("diff --git ").append(before).append(' ').append(after).append('\n');
        switch (change) {
            case DocumentChange.Added(String text) -> {
                out.append("new file mode 100644\n");
                texts(NO_FILE, "", after, text);
            }
            case DocumentChange.Removed(String text) -> {
                out.append("deleted file mode 100644\n");
                texts(before, text, NO_FILE, "");
            }
            case DocumentChange.Modified(String old, String current) -> texts(before, old, after, current);
        }
    }

    private void texts(String beforeName, String before, String afterName, String after) {
        List<String> beforeLines = Differ.split(before);
        List<String> afterLines = Differ.split(after);
        List<LineChange> changes = Differ.changes(beforeLines, afterLines, allLines);
        if (changes.isEmpty()) {
            return; // An empty file was added or removed.
        }
        header("--- ", beforeName);
        header("+++ ", afterName);
        int first = 0;
        while (first < changes.size()) {
            int last = first;
            while (last + 1 < changes.size() && contextsTouch(changes.get(last), changes.get(last + 1))) {
                last++;
            }
            hunk(beforeLines, afterLines, changes.subList(first, last + 1));
            first = last + 1;
        }
    }

    private static boolean contextsTouch(LineChange change, LineChange next) {
        return next.beforeLine() - endBefore(change) <= 2 * CONTEXT;
    }

    private void hunk(List<String> before, List<String> after, List<LineChange> changes) {
        LineChange first = changes.getFirst();
        LineChange last = changes.getLast();
        int leading = Math.min(CONTEXT, first.beforeLine() - 1);
        int trailing = Math.min(CONTEXT, before.size() + 1 - endBefore(last));
        out.append("@@ -");
        range(first.beforeLine() - leading, endBefore(last) + trailing);
        out.append(" +");
        range(first.afterLine() - leading, last.afterLine() + last.after().size() + trailing);
        out.append(" @@\n");

        int next = first.beforeLine() - leading;
        for (LineChange change : changes) {
            lines(' ', before.subList(next - 1, change.beforeLine() - 1));
            lines('-', change.before());
            lines('+', change.after());
            next = endBefore(change);
        }
        lines(' ', before.subList(next - 1, next - 1 + trailing));
    }

    private static int endBefore(LineChange change) {
        return change.beforeLine() + change.before().size();
    }

    private void range(int start, int end) {
        int count = end - start;
        out.append(count == 0 ? start - 1 : start);
        if (count != 1) {
            out.append(',').append(count);
        }
    }

    private void lines(char mark, List<String> lines) {
        for (String line : lines) {
            out.append(mark).append(line);
            if (!line.endsWith("\n")) {
                out.append("\n\\ No newline at end of file\n");
            }
        }
    }

    private void header(String mark, String name) {
        out.append(mark).append(name);
        if (name.indexOf(' ') >= 0 && !name.startsWith("\"")) {
            out.append('\t'); // Tells patch tools where the name ends.
        }
        out.append('\n');
    }

    /** Quotes names the way git does if they would break the format. */
    private static String name(String path) {
        if (path.chars().noneMatch(c -> c < ' ' || c == '"' || c == '\\' || c == 0x7F)) {
            return path;
        }
        StringBuilder quoted = new StringBuilder("\"");
        path.chars().forEach(c -> {
            switch (c) {
                case '\n' -> quoted.append("\\n");
                case '\t' -> quoted.append("\\t");
                case '"', '\\' -> quoted.append('\\').append((char) c);
                default -> {
                    if (c < ' ' || c == 0x7F) {
                        quoted.append(String.format("\\%03o", c));
                    } else {
                        quoted.append((char) c);
                    }
                }
            }
        });
        return quoted.append('"').toString();
    }
}
