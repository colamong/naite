package io.github.colamong.naite;

import io.github.colamong.naite.internal.Keys;
import java.time.Instant;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/** The full state of a bundle at one version. The documents cannot be modified. */
public record Snapshot(
        long version,
        Instant createdAt,
        Optional<String> author,
        Optional<String> message,
        Map<String, String> documents) {

    public Snapshot {
        Objects.requireNonNull(createdAt);
        Objects.requireNonNull(author);
        Objects.requireNonNull(message);
        documents = Collections.unmodifiableMap(new LinkedHashMap<>(documents));
    }

    /** Names the documents without their text. */
    @Override
    public String toString() {
        return "Snapshot[version=" + version + ", createdAt=" + createdAt
                + author.map(name -> ", author=" + name).orElse("")
                + message.map(text -> ", message=" + text).orElse("")
                + ", documents=" + Keys.summary(documents.keySet()) + "]";
    }
}
