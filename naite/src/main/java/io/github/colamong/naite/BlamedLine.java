package io.github.colamong.naite;

import java.util.Objects;
import java.util.Optional;

/**
 * A line of a document and the version that wrote it.
 *
 * @param text the line with its line break, so that joining the lines gives the document back
 * @param changedIn the version that added the line or changed it last; empty if the line is as old as the oldest version
 *     that retention has kept, because then nobody knows any more
 */
public record BlamedLine(String text, Optional<VersionInfo> changedIn) {

    public BlamedLine {
        Objects.requireNonNull(text);
        Objects.requireNonNull(changedIn);
    }
}
