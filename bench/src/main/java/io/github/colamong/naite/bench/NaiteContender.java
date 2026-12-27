package io.github.colamong.naite.bench;

import io.github.colamong.naite.Changes;
import io.github.colamong.naite.Naite;
import io.github.colamong.naite.Retention;
import java.util.Map;
import java.util.Set;

final class NaiteContender implements Contender {

    /** What the caller hands over: the same as the opponent gets. */
    enum Input {
        WHOLE_STATE,
        CHANGES
    }

    /** Whether it remembers the latest versions, as it does by default. */
    enum HeadCache {
        DEFAULT,
        OFF
    }

    private final Database database;
    private final Naite naite;
    private final Input input;
    private final HeadCache headCache;

    NaiteContender(Database database, Input input, HeadCache headCache) {
        this.database = database;
        Naite.Builder builder = Naite.jdbc(database.dataSource());
        this.naite = (headCache == HeadCache.OFF ? builder.headCacheBytes(0) : builder).build();
        this.input = input;
        this.headCache = headCache;
    }

    @Override
    public String name() {
        return headCache == HeadCache.OFF ? "naite-no-cache" : "naite";
    }

    @Override
    public void reset() {
        database.reset();
        Naite.createSchema(database.dataSource());
    }

    @Override
    public long save(String bundle, long expected, Map<String, String> state, Set<String> changedKeys) {
        if (input == Input.WHOLE_STATE) {
            return naite.save(bundle, expected, state);
        }
        Changes.Builder changes = Changes.builder();
        for (String key : changedKeys) {
            String text = state.get(key);
            if (text == null) {
                changes.remove(key);
            } else {
                changes.put(key, text);
            }
        }
        return naite.save(bundle, expected, changes.build());
    }

    @Override
    public Map<String, String> latest(String bundle) {
        return naite.latest(bundle).orElseThrow().documents();
    }

    @Override
    public Map<String, String> read(String bundle, long version) {
        return naite.read(bundle, version).documents();
    }

    @Override
    public int list(String bundle) {
        return naite.versions(bundle).size();
    }

    @Override
    public int diff(String bundle, long before, long after) {
        return naite.diff(bundle, before, after).changes().size();
    }

    @Override
    public void prune(String bundle, int keepLast) {
        naite.prune(bundle, Retention.maxVersions(keepLast));
    }

    @Override
    public void vacuumIfDue() {
        database.vacuumIfDue();
    }

    @Override
    public long sizeBytes() {
        return database.sizeBytes();
    }

    @Override
    public void close() {
        database.close();
    }
}
