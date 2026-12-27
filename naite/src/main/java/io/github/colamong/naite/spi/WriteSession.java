package io.github.colamong.naite.spi;

import java.util.Collection;
import java.util.List;
import java.util.Map;

/** What the next version of a locked bundle is built from. Do not modify the arrays: they are not copies. */
public interface WriteSession {

    /** The latest version, or {@link Head#NEW} if the bundle does not exist yet. */
    Head head();

    /** The latest documents without their content. */
    List<HeadDoc> docs();

    /** The compressed content of the given documents by document id. */
    Map<Integer, byte[]> contents(Collection<Integer> docIds);
}
