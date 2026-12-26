package io.github.colamong.naite;

import java.time.Instant;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

/** The full state of a bundle at one version. The documents cannot be modified. */
public record Snapshot(
        long version,
        Instant createdAt,
        Optional<String> author,
        Optional<String> message,
        Map<String, String> documents) {

    public Snapshot {
        documents = Collections.unmodifiableMap(new LinkedHashMap<>(documents));
    }
}
