package io.github.colamong.naite;

import io.github.colamong.naite.internal.Differ;
import java.util.List;
import java.util.Objects;

/** What happened to one document between two versions. */
public sealed interface DocumentChange {

    record Added(String after) implements DocumentChange {

        public Added {
            Objects.requireNonNull(after);
        }
    }

    record Removed(String before) implements DocumentChange {

        public Removed {
            Objects.requireNonNull(before);
        }
    }

    record Modified(String before, String after) implements DocumentChange {

        public Modified {
            Objects.requireNonNull(before);
            Objects.requireNonNull(after);
        }

        /**
         * Compares the texts line by line. Each call does the work again. It can take seconds for texts of many
         * megabytes, so check their length first if they come from people you do not trust.
         */
        public List<LineChange> lines() {
            return Differ.lines(before, after);
        }
    }
}
