package io.github.colamong.naite.bench;

import java.util.Map;
import java.util.Set;

/** The same contender under another name, for comparing it with itself. */
record Renamed(String name, Contender contender) implements Contender {

    @Override
    public void reset() {
        contender.reset();
    }

    @Override
    public long save(String bundle, long expected, Map<String, String> state, Set<String> changedKeys) {
        return contender.save(bundle, expected, state, changedKeys);
    }

    @Override
    public Map<String, String> latest(String bundle) {
        return contender.latest(bundle);
    }

    @Override
    public Map<String, String> read(String bundle, long version) {
        return contender.read(bundle, version);
    }

    @Override
    public int list(String bundle) {
        return contender.list(bundle);
    }

    @Override
    public int diff(String bundle, long before, long after) {
        return contender.diff(bundle, before, after);
    }

    @Override
    public void prune(String bundle, int keepLast) {
        contender.prune(bundle, keepLast);
    }

    @Override
    public void vacuumIfDue() {
        contender.vacuumIfDue();
    }

    @Override
    public long sizeBytes() {
        return contender.sizeBytes();
    }

    @Override
    public void close() {
        contender.close();
    }
}
