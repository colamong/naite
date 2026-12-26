package io.github.colamong.naite.spi;

import io.github.colamong.naite.Retention;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Map;

/** One write to a locked bundle. */
public interface WriteSession {

    /** The latest version, or {@link Head#NEW} if the bundle does not exist yet. */
    Head head();

    /** The latest documents without their content. */
    List<HeadDoc> docs();

    /** The compressed content of the given documents by document id. */
    Map<Integer, byte[]> contents(Collection<Integer> docIds);

    void apply(HeadUpdate update);

    int prune(Retention retention, Instant now);
}
