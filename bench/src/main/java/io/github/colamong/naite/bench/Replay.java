package io.github.colamong.naite.bench;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/** Saves a history forwards and backwards again and again, so that every change is as large as a real one. */
final class Replay {

    private final Corpus corpus;
    private final List<Set<String>> changedKeys = new ArrayList<>();
    private long version;
    private int position;
    private int step = 1;

    Replay(Corpus corpus) {
        this.corpus = corpus;
        for (int i = 0; i < corpus.versions().size(); i++) {
            changedKeys.add(corpus.changedKeys(i));
        }
    }

    /** Saves the next version to every given bundle. */
    long save(Contender contender, String... bundles) {
        Set<String> changed = changedKeys.get(version == 0 ? 0 : Math.max(position, position - step));
        for (String bundle : bundles) {
            contender.save(bundle, version, corpus.versions().get(position), changed);
        }
        int last = corpus.versions().size() - 1;
        if (position + step > last || position + step < 0) {
            step = -step;
        }
        position += step;
        return ++version;
    }
}
