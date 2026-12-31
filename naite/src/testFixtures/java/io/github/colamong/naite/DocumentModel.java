package io.github.colamong.naite;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.NavigableMap;
import java.util.Objects;
import java.util.Optional;

/** Follows one document through full copies of all kept versions, from the oldest on and in the simplest way. */
public final class DocumentModel {

    private DocumentModel() {}

    /** @param version empty if nobody knows */
    public record Line(String text, Optional<Long> version) {}

    /** The versions that changed the document, newest first. */
    public static List<Long> changes(NavigableMap<Long, Map<String, String>> kept, String key) {
        List<Long> changes = new ArrayList<>();
        kept.forEach((version, state) -> {
            boolean known = version == 1 || kept.containsKey(version - 1);
            String before = version == 1 || !known ? null : kept.get(version - 1).get(key);
            if (known && !Objects.equals(before, state.get(key))) {
                changes.addFirst(version);
            }
        });
        return changes;
    }

    public static List<Line> blame(NavigableMap<Long, Map<String, String>> kept, String key, long blamed) {
        String before = null;
        List<Line> lines = new ArrayList<>();
        for (long version : kept.headMap(blamed, true).keySet()) {
            String text = kept.get(version).get(key);
            Optional<Long> writer =
                    version == kept.firstKey() && version > 1 ? Optional.empty() : Optional.of(version);
            if (text == null) {
                lines.clear();
            } else {
                List<LineChange> changes =
                        new DocumentChange.Modified(before == null ? "" : before, text).lines();
                for (LineChange change : changes.reversed()) { // From the end, so that the numbers stay right.
                    int start = change.beforeLine() - 1;
                    lines.subList(start, start + change.before().size()).clear();
                    lines.addAll(start, change.after().stream().map(line -> new Line(line, writer)).toList());
                }
            }
            before = text;
        }
        return Collections.unmodifiableList(lines);
    }
}
