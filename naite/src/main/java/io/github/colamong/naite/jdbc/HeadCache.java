package io.github.colamong.naite.jdbc;

import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Remembers the latest versions that were used last. An entry may be out of date at any time, because other servers write
 * too. So whoever uses one has to let the database check it.
 */
final class HeadCache {

    private final long maxBytes;
    private final Map<String, KnownHead> heads = new LinkedHashMap<>(16, 0.75f, true);
    private long bytes;

    /** @param maxBytes about how much memory to use; 0 to remember nothing */
    HeadCache(long maxBytes) {
        if (maxBytes < 0) {
            throw new IllegalArgumentException("the size of the cache must not be negative");
        }
        this.maxBytes = maxBytes;
    }

    synchronized KnownHead get(String bundle) {
        return heads.get(bundle);
    }

    synchronized void put(String bundle, KnownHead head) {
        forget(bundle);
        long added = head.bytes();
        if (added > maxBytes) {
            return;
        }
        heads.put(bundle, head);
        bytes += added;
        Iterator<KnownHead> oldest = heads.values().iterator();
        while (bytes > maxBytes) {
            bytes -= oldest.next().bytes();
            oldest.remove();
        }
    }

    synchronized void forget(String bundle) {
        KnownHead old = heads.remove(bundle);
        if (old != null) {
            bytes -= old.bytes();
        }
    }
}
