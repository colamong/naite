package io.github.colamong.naite;

import io.github.colamong.naite.internal.Keys;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

/** The documents to write and remove in one version. Documents that are not named stay as they are. */
public final class Changes {

    private final Map<String, String> puts;
    private final Set<String> removals;

    private Changes(Map<String, String> puts, Set<String> removals) {
        this.puts = Collections.unmodifiableMap(new LinkedHashMap<>(puts));
        this.removals = Collections.unmodifiableSet(new LinkedHashSet<>(removals));
    }

    public static Builder builder() {
        return new Builder();
    }

    public Map<String, String> puts() {
        return puts;
    }

    public Set<String> removals() {
        return removals;
    }

    /** Names the documents without their text. */
    @Override
    public String toString() {
        return "Changes[puts=" + Keys.summary(puts.keySet()) + ", removals=" + Keys.summary(removals) + "]";
    }

    public static final class Builder {

        private final Map<String, String> puts = new LinkedHashMap<>();
        private final Set<String> removals = new LinkedHashSet<>();

        private Builder() {}

        /** Creates or replaces a document. */
        public Builder put(String key, String text) {
            requireUnused(key);
            if (text == null) {
                throw new IllegalArgumentException("document text must not be null; use remove(key) to delete");
            }
            puts.put(key, text);
            return this;
        }

        /** Deletes a document. Saving fails if the document does not exist. */
        public Builder remove(String key) {
            requireUnused(key);
            removals.add(key);
            return this;
        }

        public Changes build() {
            return new Changes(puts, removals);
        }

        private void requireUnused(String key) {
            if (key == null) {
                throw new IllegalArgumentException("document key must not be null");
            }
            if (puts.containsKey(key) || removals.contains(key)) {
                throw new IllegalArgumentException("document key is named twice in one change: " + key);
            }
        }
    }
}
