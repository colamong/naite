package io.github.colamong.naite;

import java.util.Objects;
import java.util.Optional;

/** Who made a version and why. Both parts are optional. */
public record Commit(Optional<String> author, Optional<String> message) {

    private static final Commit NONE = new Commit(Optional.empty(), Optional.empty());

    public Commit {
        Objects.requireNonNull(author, "author");
        Objects.requireNonNull(message, "message");
    }

    public static Commit none() {
        return NONE;
    }

    public static Commit by(String author) {
        return new Commit(Optional.ofNullable(author), Optional.empty());
    }

    /** Returns a copy of this commit with the given message. */
    public Commit message(String message) {
        return new Commit(author, Optional.ofNullable(message));
    }
}
