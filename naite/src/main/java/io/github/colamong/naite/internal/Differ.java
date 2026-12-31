package io.github.colamong.naite.internal;

import io.github.colamong.naite.DocumentChange;
import io.github.colamong.naite.LineChange;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.SortedMap;
import java.util.TreeMap;
import java.util.stream.IntStream;

/** Compares sets of documents document by document, and documents line by line. */
public final class Differ {

    private Differ() {}

    /** Returns the documents that differ, sorted by key. */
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
        return changes;
    }

    public static List<LineChange> lines(String before, String after) {
        List<String> linesBefore = split(before);
        List<String> linesAfter = split(after);
        return changes(linesBefore, linesAfter, (long) linesBefore.size() + linesAfter.size());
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

    /** Counts the parts that {@link #split} returns. */
    static long countLines(String text) {
        long lineFeeds = text.chars().filter(c -> c == '\n').count();
        return text.isEmpty() || text.endsWith("\n") ? lineFeeds : lineFeeds + 1;
    }

    /** @param allLines the lines of everything the caller is about to compare; the more, the less thorough */
    static List<LineChange> changes(List<String> before, List<String> after, long allLines) {
        ChangedLines changed = changedLines(before, after, allLines);
        BitSet changedBefore = changed.before();
        BitSet changedAfter = changed.after();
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
                        before.subList(i, endBefore),
                        j + 1,
                        after.subList(j, endAfter)));
            }
            i = endBefore + 1; // The next line is the same on both sides.
            j = endAfter + 1;
        }
        return List.copyOf(changes);
    }

    /** The positions of the lines that have no partner on the other side. */
    record ChangedLines(BitSet before, BitSet after) {}

    /**
     * Lines that both texts start or end with are partners, whatever else is possible. So a caller who has left them out
     * already gets the same answer.
     *
     * @param allLines as in {@link #changes}
     */
    static ChangedLines changedLines(List<String> before, List<String> after, long allLines) {
        int shorter = Math.min(before.size(), after.size());
        int start = 0;
        while (start < shorter && before.get(start).equals(after.get(start))) {
            start++;
        }
        int end = 0;
        while (end < shorter - start
                && before.get(before.size() - 1 - end).equals(after.get(after.size() - 1 - end))) {
            end++;
        }
        BitSet changedBefore = new BitSet();
        BitSet changedAfter = new BitSet();
        markChanges(
                before.subList(start, before.size() - end),
                changedBefore,
                after.subList(start, after.size() - end),
                changedAfter,
                LineMatcher.stepsFor(allLines));
        return new ChangedLines(shifted(changedBefore, start), shifted(changedAfter, start));
    }

    private static BitSet shifted(BitSet lines, int by) {
        return by == 0 ? lines : lines.stream().map(line -> line + by).collect(BitSet::new, BitSet::set, BitSet::or);
    }

    /**
     * Marks the lines that have no partner on the other side. Lines that occur on one side only are marked first: they
     * cannot match, and leaving them out makes the rest cheaper.
     */
    private static void markChanges(
            List<String> before, BitSet changedBefore, List<String> after, BitSet changedAfter, int maxSteps) {
        Map<String, Integer> numbers = new HashMap<>(); // Numbers compare faster than lines.
        int[] candidatesBefore = candidates(before, new HashSet<>(after), numbers, changedBefore);
        int[] candidatesAfter = candidates(after, new HashSet<>(before), numbers, changedAfter);
        LineMatcher.Unmatched unmatched = LineMatcher.compare(
                numbersOf(before, candidatesBefore, numbers), numbersOf(after, candidatesAfter, numbers), maxSteps);
        unmatched.before().stream().forEach(i -> changedBefore.set(candidatesBefore[i]));
        unmatched.after().stream().forEach(i -> changedAfter.set(candidatesAfter[i]));
    }

    /** Returns the positions of the lines that also occur in {@code other}, and marks the rest as changed. */
    private static int[] candidates(
            List<String> lines, Set<String> other, Map<String, Integer> numbers, BitSet changed) {
        IntStream.Builder candidates = IntStream.builder();
        for (int i = 0; i < lines.size(); i++) {
            if (other.contains(lines.get(i))) {
                numbers.putIfAbsent(lines.get(i), numbers.size());
                candidates.add(i);
            } else {
                changed.set(i);
            }
        }
        return candidates.build().toArray();
    }

    private static int[] numbersOf(List<String> lines, int[] positions, Map<String, Integer> numbers) {
        return Arrays.stream(positions).map(i -> numbers.get(lines.get(i))).toArray();
    }
}
