package io.github.colamong.naite.internal;

import java.util.Collection;
import java.util.stream.Collectors;

/** Describes sets of documents for logs, where their text does not belong. */
public final class Keys {

    private static final int MAX_SHOWN = 10;

    private Keys() {}

    /** Returns the number of keys and the first ones, such as {@code 2 [a, b]}. */
    public static String summary(Collection<String> keys) {
        String shown = keys.stream().limit(MAX_SHOWN).collect(Collectors.joining(", "));
        return keys.size() + " [" + shown + (keys.size() > MAX_SHOWN ? ", ...]" : "]");
    }
}
