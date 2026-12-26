package io.github.colamong.naite.bench;

import java.util.Map;
import java.util.Set;

/** One way to keep versions of document bundles in PostgreSQL. */
interface Contender extends AutoCloseable {

    String name();

    /** Drops everything and creates empty tables. */
    void reset();

    /**
     * @param expected the version that must be the latest, or 0 for a new bundle
     * @param changedKeys the keys that differ from that version, including removed ones
     * @return the new version
     */
    long save(String bundle, long expected, Map<String, String> state, Set<String> changedKeys);

    Map<String, String> latest(String bundle);

    Map<String, String> read(String bundle, long version);

    /** Returns how many versions the list has. */
    int list(String bundle);

    /** Returns how many documents differ. */
    int diff(String bundle, long before, long after);

    /** Whether there is a documented way to remove old versions. */
    default boolean canPrune() {
        return true;
    }

    default void prune(String bundle, int keepLast) {
        throw new UnsupportedOperationException(name() + " cannot remove old versions");
    }

    /** Vacuums the tables that autovacuum would vacuum by its default settings. */
    void vacuumIfDue();

    /** All tables. */
    long sizeBytes();

    /** Without tables that belong to the application rather than to the tool. */
    default long historyBytes() {
        return sizeBytes();
    }

    @Override
    void close();
}
