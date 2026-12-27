package io.github.colamong.naite.internal;

import com.github.difflib.algorithm.Change;
import com.github.difflib.algorithm.myers.MyersDiffWithLinearSpace;
import io.github.colamong.naite.DocumentChange;
import io.github.colamong.naite.LineChange;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.SortedMap;
import java.util.TreeMap;

/** Compares sets of documents document by document, and documents line by line. */
public final class Differ {

    private Differ() {}

    /** Returns the documents that differ, sorted by key. The result cannot be modified. */
    public static SortedMap<String, DocumentChange> diff(Map<String, String> old, Map<String, String> current) {
        TreeMap<String, DocumentChange> changes = new TreeMap<>(Hashes.KEY_ORDER);
        old.forEach((key, text) -> {
            String newer = current.get(key);
            if (newer == null) {
                changes.put(key, new DocumentChange.Removed(text));
            } else if (!newer.equals(text)) {
                changes.put(key, new DocumentChange.Modified(text, newer));
            }
        });
        current.forEach((key, text) -> {
            if (!old.containsKey(key)) {
                changes.put(key, new DocumentChange.Added(text));
            }
        });
        return Collections.unmodifiableSortedMap(changes);
    }

    public static List<LineChange> lines(String before, String after) {
        return changes(split(before), split(after));
    }

    /** Splits after each line feed, so that joining the lines gives the text back. */
    static List<String> split(String text) {
        List<String> lines = new ArrayList<>();
        int start = 0;
        while (start < text.length()) {
            int lineFeed = text.indexOf('\n', start);
            int end = lineFeed < 0 ? text.length() : lineFeed + 1;
            lines.add(text.substring(start, end));
            start = end;
        }
        return lines;
    }

    static List<LineChange> changes(List<String> before, List<String> after) {
        BitSet changedBefore = new BitSet();
        BitSet changedAfter = new BitSet();
        markChanges(before, changedBefore, after, changedAfter);

        List<LineChange> changes = new ArrayList<>();
        int i = 0;
        int j = 0;
        while (i < before.size() || j < after.size()) {
            int endBefore = changedBefore.nextClearBit(i);
            int endAfter = changedAfter.nextClearBit(j);
            if (endBefore > i || endAfter > j) {
                LineChange.Type type = endBefore == i
                        ? LineChange.Type.INSERT
                        : endAfter == j ? LineChange.Type.DELETE : LineChange.Type.REPLACE;
                changes.add(new LineChange(
                        type,
                        i + 1,
                        List.copyOf(before.subList(i, endBefore)),
                        j + 1,
                        List.copyOf(after.subList(j, endAfter))));
            }
            i = endBefore + 1; // The next line is the same on both sides.
            j = endAfter + 1;
        }
        return List.copyOf(changes);
    }

    /**
     * Marks the lines that have no partner on the other side. Lines that occur on one side only are marked
     * first: they cannot match, and the algorithm is quadratic in the number of differences.
     */
    private static void markChanges(
            List<String> before, BitSet changedBefore, List<String> after, BitSet changedAfter) {
        Map<String, Integer> numbers = new HashMap<>(); // Numbers compare faster than lines.
        List<Integer> candidatesBefore = candidates(before, new HashSet<>(after), numbers, changedBefore);
        List<Integer> candidatesAfter = candidates(after, new HashSet<>(before), numbers, changedAfter);
        List<Integer> numbersBefore = numbersOf(before, candidatesBefore, numbers);
        List<Integer> numbersAfter = numbersOf(after, candidatesAfter, numbers);
        for (Change change : new MyersDiffWithLinearSpace<Integer>().computeDiff(numbersBefore, numbersAfter, null)) {
            candidatesBefore.subList(change.startOriginal, change.endOriginal).forEach(changedBefore::set);
            candidatesAfter.subList(change.startRevised, change.endRevised).forEach(changedAfter::set);
        }
    }

    /** Returns the positions of the lines that also occur in {@code other}, and marks the rest as changed. */
    private static List<Integer> candidates(
            List<String> lines, Set<String> other, Map<String, Integer> numbers, BitSet changed) {
        List<Integer> candidates = new ArrayList<>();
        for (int i = 0; i < lines.size(); i++) {
            if (other.contains(lines.get(i))) {
                numbers.putIfAbsent(lines.get(i), numbers.size());
                candidates.add(i);
            } else {
                changed.set(i);
            }
        }
        return candidates;
    }

    private static List<Integer> numbersOf(
            List<String> lines, List<Integer> positions, Map<String, Integer> numbers) {
        return new ArrayList<>(positions.stream().map(lines::get).map(numbers::get).toList());
    }
}
