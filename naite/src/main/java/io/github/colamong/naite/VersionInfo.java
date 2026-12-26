package io.github.colamong.naite;

import java.time.Instant;
import java.util.Optional;

/** A version without its documents. */
public record VersionInfo(long version, Instant createdAt, Optional<String> author, Optional<String> message) {}
