package io.github.colamong.naite;

import java.util.List;
import java.util.Objects;

/**
 * Neighboring lines that differ. Lines keep their line break, so a changed line ending is a change.
 *
 * @param beforeLine number of the first old line, counted from 1; for an insertion, the line it goes in front of
 * @param afterLine number of the first new line, counted from 1; for a deletion, the line that took its place
 */
public record LineChange(Type type, int beforeLine, List<String> before, int afterLine, List<String> after) {

    public LineChange {
        Objects.requireNonNull(type);
        before = List.copyOf(before);
        after = List.copyOf(after);
    }

    public enum Type {
        INSERT,
        DELETE,
        REPLACE
    }
}
