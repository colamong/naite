package io.github.colamong.naite.spi;

import java.util.List;
import java.util.Optional;

/**
 * Everything one new version changes.
 *
 * @param added documents with new numbers
 * @param changed documents that keep their number and key
 * @param removals numbers of the documents that are gone
 * @param superseded the version that was the latest until now; empty for the first version
 * @param cutoff which versions to remove afterwards, as {@link BundleStorage#prune} does; empty for none
 */
public record HeadUpdate(
        Head head,
        List<HeadContent> added,
        List<HeadContent> changed,
        List<Integer> removals,
        Optional<HistoryRow> superseded,
        Optional<Cutoff> cutoff) {}
