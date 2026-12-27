package io.github.colamong.naite.spi;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** One write to a locked bundle. */
public interface WriteSession {

    /** The latest version, or {@link Head#NEW} if the bundle does not exist yet. */
    Head head();

    /** The latest documents without their content. */
    List<HeadDoc> docs();

    /** The compressed content of the given documents by document id. */
    Map<Integer, byte[]> contents(Collection<Integer> docIds);

    /**
     * Writes the new version, then removes older versions as {@link BundleStorage#prune} does.
     * This is the last call of a write, so a storage may make the changes visible right away.
     */
    void apply(HeadUpdate update, Optional<Cutoff> cutoff);
}
