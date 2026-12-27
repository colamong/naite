package io.github.colamong.naite.internal;

import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.ToLongFunction;

/** Remembers something about each of the bundles that were used last, in about as much memory as it is given. */
public final class RecentlyUsed<V> {

    private final long maxBytes;
    private final ToLongFunction<V> size;
    private final Map<String, V> values = new LinkedHashMap<>(16, 0.75f, true);
    private long bytes;

    /**
     * @param maxBytes about how much memory to use; 0 to remember nothing
     * @param size how many bytes a value takes; always the same for the same value
     */
    public RecentlyUsed(long maxBytes, ToLongFunction<V> size) {
        if (maxBytes < 0) {
            throw new IllegalArgumentException("the size of a cache must not be negative");
        }
        this.maxBytes = maxBytes;
        this.size = size;
    }

    /** Returns null if nothing is remembered. */
    public synchronized V get(String bundle) {
        return values.get(bundle);
    }

    public synchronized void put(String bundle, V value) {
        forget(bundle);
        long added = bytes(bundle, value);
        if (added > maxBytes) {
            return;
        }
        values.put(bundle, value);
        bytes += added;
        Iterator<Map.Entry<String, V>> oldest = values.entrySet().iterator();
        while (bytes > maxBytes) {
            Map.Entry<String, V> entry = oldest.next();
            bytes -= bytes(entry.getKey(), entry.getValue());
            oldest.remove();
        }
    }

    public synchronized void forget(String bundle) {
        V old = values.remove(bundle);
        if (old != null) {
            bytes -= bytes(bundle, old);
        }
    }

    private long bytes(String bundle, V value) {
        return bytes(bundle) + size.applyAsLong(value);
    }

    /** The most that the text can take in memory. */
    public static long bytes(String text) {
        return 2L * text.length();
    }
}
