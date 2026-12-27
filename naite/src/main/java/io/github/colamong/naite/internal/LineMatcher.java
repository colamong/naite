package io.github.colamong.naite.internal;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.IntStream;

/**
 * Finds the lines that two texts do not share, with the linear-space algorithm of Eugene W. Myers, "An O(ND) Difference
 * Algorithm and Its Variations" (1986). Lines are given as numbers from 0: equal lines have equal numbers.
 *
 * <p>The search for a place to split a region gives up after a number of steps, which is smaller for very large texts,
 * and splits at the farthest point it has reached. So the time grows with the length of the texts and not with the number
 * of differences. That handles large blocks that moved badly, so then the texts are also divided at the lines that occur
 * once on each side, and at runs of the same line. The result with the fewest changes counts.
 *
 * <p>The result always turns one text into the other. It is the shortest one if no search has given up, which is certain
 * up to twice as many changed lines as there are steps.
 */
final class LineMatcher {

    /** The steps of a search, unless the texts are very large. */
    static final int MAX_STEPS = 256;

    /** Fewer steps save little more time and mark many more lines than necessary. */
    private static final int MIN_STEPS = 32;

    /** Steps times lines. Above it, a text of many short lines would take many seconds. */
    private static final long MAX_WORK = 1L << 26;

    /** Runs of the same line are compared as a whole if they are at least this long on average. */
    private static final int MIN_RUN = 4;

    private static final int UNREACHABLE = -1;
    private static final int REPEATED = -1;

    private final int[] before;
    private final int[] after;
    private final BitSet changedBefore = new BitSet();
    private final BitSet changedAfter = new BitSet();
    private final int maxSteps;

    /** How far each diagonal has come, seen from the start and from the end. Index {@code middle} is the diagonal 0. */
    private final int[] forward;

    private final int[] backward;
    private final int middle;

    private LineMatcher(int[] before, int[] after, int maxSteps) {
        if (maxSteps < 1) {
            throw new IllegalArgumentException("the search must take a step to get anywhere");
        }
        this.before = before;
        this.after = after;
        this.maxSteps = maxSteps;
        this.middle = maxSteps + 1;
        this.forward = new int[2 * middle + 1];
        this.backward = new int[2 * middle + 1];
    }

    /** The positions of the lines without a partner on the other side. */
    record Unmatched(BitSet before, BitSet after) {

        private int lines() {
            return before.cardinality() + after.cardinality();
        }
    }

    static Unmatched compare(int[] before, int[] after) {
        return compare(before, after, stepsFor((long) before.length + after.length));
    }

    /** How long to search in texts with so many lines in total: as long as possible, unless they are very large. */
    static int stepsFor(long lines) {
        return Math.clamp(MAX_WORK / Math.max(lines, 1), MIN_STEPS, MAX_STEPS);
    }

    static Unmatched compare(int[] before, int[] after, int maxSteps) {
        LineMatcher matcher = new LineMatcher(before, after, maxSteps);
        Region everything = matcher.withoutCommonEnds(new Region(0, before.length, 0, after.length));
        if (everything.isOneSided()) {
            return matcher.unmatched(List.of(everything), Integer.MAX_VALUE);
        }
        Optional<Point> meeting = matcher.meeting(everything);
        if (meeting.isPresent()) { // Each part needs fewer steps than the whole, so no search gives up from here on.
            return matcher.unmatched(everything.splitAt(meeting.get()), Integer.MAX_VALUE);
        }
        int[] unique = matcher.uniqueOnBothSides(everything);
        if (unique.length == everything.shorterSide()) {
            // No other line has a partner, so pairing up the most unique lines is the best there is.
            return matcher.unmatched(matcher.between(unique, everything), Integer.MAX_VALUE);
        }
        List<List<Region>> divisions = new ArrayList<>();
        if (unique.length > 0) {
            divisions.add(matcher.between(unique, everything));
        }
        matcher.betweenRuns(everything).ifPresent(divisions::add);
        divisions.add(List.of(everything));
        Unmatched best = matcher.unmatched(divisions.getFirst(), Integer.MAX_VALUE);
        for (List<Region> division : divisions.subList(1, divisions.size())) {
            Unmatched other = new LineMatcher(before, after, maxSteps).unmatched(division, best.lines());
            best = other.lines() < best.lines() ? other : best;
        }
        return best;
    }

    /** The lines from {@code x} to {@code endX} before, and from {@code y} to {@code endY} after. */
    private record Region(int x, int endX, int y, int endY) {

        boolean isOneSided() {
            return x == endX || y == endY;
        }

        int shorterSide() {
            return Math.min(endX - x, endY - y);
        }

        /** Returns the last part first. */
        List<Region> splitAt(Point point) {
            return List.of(
                    new Region(x + point.x, endX, y + point.y, endY), new Region(x, x + point.x, y, y + point.y));
        }
    }

    /** How many lines on each side belong to the first part of a region. */
    private record Point(int x, int y) {}

    /** Compares each region on its own. Stops early, with an incomplete result, at more than {@code enough} changes. */
    private Unmatched unmatched(List<Region> separate, int enough) {
        Deque<Region> regions = new ArrayDeque<>(separate);
        long changes = 0;
        while (!regions.isEmpty() && changes <= enough) {
            Region region = withoutCommonEnds(regions.pop());
            if (region.isOneSided()) {
                changedBefore.set(region.x, region.endX);
                changedAfter.set(region.y, region.endY);
                changes += region.endX - region.x + region.endY - region.y;
                continue;
            }
            region.splitAt(meeting(region).orElseGet(() -> farthest(region))).forEach(regions::push);
        }
        return new Unmatched(changedBefore, changedAfter);
    }

    private Region withoutCommonEnds(Region region) {
        int x = region.x;
        int y = region.y;
        int endX = region.endX;
        int endY = region.endY;
        while (x < endX && y < endY && before[x] == after[y]) {
            x++;
            y++;
        }
        while (x < endX && y < endY && before[endX - 1] == after[endY - 1]) {
            endX--;
            endY--;
        }
        return new Region(x, endX, y, endY);
    }

    /**
     * Walks from both ends of the region, one changed line per step, until the two walks meet or take too long. The
     * region starts and ends with a change, so neither part is the whole region.
     */
    private Optional<Point> meeting(Region region) {
        int width = region.endX - region.x;
        int height = region.endY - region.y;
        int delta = width - height;
        int diagonals = Math.min(maxSteps, (width + height + 1) / 2) + 1;
        Arrays.fill(forward, middle - diagonals, middle + diagonals + 1, UNREACHABLE);
        Arrays.fill(backward, middle - diagonals, middle + diagonals + 1, UNREACHABLE);
        for (int step = 0; step <= maxSteps; step++) {
            for (int diagonal = -step; diagonal <= step; diagonal += 2) {
                int x = advance(forward, step, diagonal, width, height);
                if (x == UNREACHABLE) {
                    continue;
                }
                int y = x - diagonal;
                while (x < width && y < height && before[region.x + x] == after[region.y + y]) {
                    x++;
                    y++;
                }
                forward[middle + diagonal] = x;
                if (meets(backward, delta - diagonal, step - 1, x, width)) {
                    return Optional.of(new Point(x, y));
                }
            }
            for (int diagonal = -step; diagonal <= step; diagonal += 2) {
                int x = advance(backward, step, diagonal, width, height);
                if (x == UNREACHABLE) {
                    continue;
                }
                int y = x - diagonal;
                while (x < width && y < height && before[region.endX - 1 - x] == after[region.endY - 1 - y]) {
                    x++;
                    y++;
                }
                backward[middle + diagonal] = x;
                if (meets(forward, delta - diagonal, step, x, width)) {
                    return Optional.of(new Point(width - x, height - y));
                }
            }
        }
        return Optional.empty();
    }

    /** Takes one more changed line, from whichever neighbouring diagonal gets farther. */
    private int advance(int[] reached, int step, int diagonal, int width, int height) {
        if (step == 0) {
            return 0;
        }
        int afterRemoval = reached[middle + diagonal - 1];
        int x = afterRemoval == UNREACHABLE || afterRemoval == width ? UNREACHABLE : afterRemoval + 1;
        int afterInsertion = reached[middle + diagonal + 1];
        if (afterInsertion != UNREACHABLE && afterInsertion - diagonal <= height) {
            x = Math.max(x, afterInsertion);
        }
        return x;
    }

    private boolean meets(int[] other, int diagonal, int otherSteps, int x, int width) {
        if (Math.abs(diagonal) > otherSteps) {
            return false;
        }
        int reached = other[middle + diagonal];
        return reached != UNREACHABLE && reached + x >= width;
    }

    /**
     * The point where a walk of {@link #meeting} has the most lines behind it. It has to be the better one of both walks:
     * the lines that the other one has passed are read again, and there must not be more of them than are done now.
     */
    private Point farthest(Region region) {
        Point fromStart = farthest(forward);
        Point fromEnd = farthest(backward);
        return farther(fromEnd, fromStart)
                ? new Point(region.endX - region.x - fromEnd.x, region.endY - region.y - fromEnd.y)
                : fromStart;
    }

    private Point farthest(int[] reached) {
        Point best = new Point(0, 0);
        for (int diagonal = -maxSteps; diagonal <= maxSteps; diagonal++) {
            int x = reached[middle + diagonal];
            if (x != UNREACHABLE) {
                Point point = new Point(x, x - diagonal);
                best = farther(point, best) ? point : best;
            }
        }
        return best;
    }

    /** Of equally far points the more even one counts. Cutting off one side only could use up lines that match later. */
    private static boolean farther(Point point, Point other) {
        int lines = Integer.compare(point.x + point.y, other.x + other.y);
        return lines > 0 || lines == 0 && Math.abs(point.x - point.y) < Math.abs(other.x - other.y);
    }

    /** Returns the positions before of the lines that occur once on each side of the region. */
    private int[] uniqueOnBothSides(Region region) {
        Map<Integer, Integer> uniqueAfter = uniqueLines(after, region.y, region.endY);
        Map<Integer, Integer> uniqueBefore = uniqueLines(before, region.x, region.endX);
        return IntStream.range(region.x, region.endX)
                .filter(x -> uniqueBefore.containsKey(before[x]) && uniqueAfter.containsKey(before[x]))
                .toArray();
    }

    /** Pairs up the most of the unique lines that are in the same order, and returns what is between. */
    private List<Region> between(int[] unique, Region region) {
        Map<Integer, Integer> uniqueAfter = uniqueLines(after, region.y, region.endY);
        int[] partners = Arrays.stream(unique).map(x -> uniqueAfter.get(before[x])).toArray();
        List<Region> regions = new ArrayList<>();
        int x = region.x;
        int y = region.y;
        for (int i : longestIncreasing(partners)) {
            regions.add(new Region(x, unique[i], y, partners[i]));
            x = unique[i] + 1;
            y = partners[i] + 1;
        }
        regions.add(new Region(x, region.endX, y, region.endY));
        return regions;
    }

    /** Pairs up runs of the same line, whatever their length. Returns nothing if the lines hardly repeat. */
    private Optional<List<Region>> betweenRuns(Region region) {
        int[] startsBefore = runs(before, region.x, region.endX);
        int[] startsAfter = runs(after, region.y, region.endY);
        int lines = region.endX - region.x + region.endY - region.y;
        if (startsBefore.length + startsAfter.length > lines / MIN_RUN) {
            return Optional.empty();
        }
        Unmatched runs = compare(
                Arrays.stream(startsBefore).map(x -> before[x]).toArray(),
                Arrays.stream(startsAfter).map(y -> after[y]).toArray(),
                maxSteps);
        List<Region> regions = new ArrayList<>();
        int x = region.x;
        int y = region.y;
        int j = -1;
        for (int i = runs.before.nextClearBit(0); i < startsBefore.length; i = runs.before.nextClearBit(i + 1)) {
            j = runs.after.nextClearBit(j + 1);
            regions.add(new Region(x, startsBefore[i], y, startsAfter[j]));
            x = startsBefore[i];
            y = startsAfter[j];
        }
        regions.add(new Region(x, region.endX, y, region.endY));
        return Optional.of(regions);
    }

    /** Returns where a line differs from the one before it. */
    private static int[] runs(int[] lines, int start, int end) {
        return IntStream.range(start, end)
                .filter(i -> i == start || lines[i] != lines[i - 1])
                .toArray();
    }

    /** The positions of the lines that occur once, by line. */
    private static Map<Integer, Integer> uniqueLines(int[] lines, int start, int end) {
        Map<Integer, Integer> positions = new HashMap<>();
        for (int i = start; i < end; i++) {
            positions.merge(lines[i], i, (first, second) -> REPEATED);
        }
        positions.values().removeIf(position -> position == REPEATED);
        return positions;
    }

    /** Returns the indexes of the longest increasing subsequence of different values. */
    private static int[] longestIncreasing(int[] values) {
        int[] smallestEnd = new int[values.length]; // By length: the index of the smallest value that ends one.
        int[] previous = new int[values.length];
        int length = 0;
        for (int i = 0; i < values.length; i++) {
            int low = 0;
            int high = length;
            while (low < high) {
                int half = (low + high) >>> 1;
                if (values[smallestEnd[half]] < values[i]) {
                    low = half + 1;
                } else {
                    high = half;
                }
            }
            previous[i] = low == 0 ? -1 : smallestEnd[low - 1];
            smallestEnd[low] = i;
            length = Math.max(length, low + 1);
        }
        int[] indexes = new int[length];
        for (int i = length - 1, index = length == 0 ? -1 : smallestEnd[length - 1]; i >= 0; i--) {
            indexes[i] = index;
            index = previous[index];
        }
        return indexes;
    }
}
