package io.github.colamong.naite.spi;

import java.util.List;
import java.util.Optional;

/**
 * Everything one new version changes.
 *
 * @param superseded the version that was the latest until now; empty for the first version
 */
public record HeadUpdate(
        Head head, List<HeadContent> upserts, List<Integer> removals, Optional<HistoryRow> superseded) {}
