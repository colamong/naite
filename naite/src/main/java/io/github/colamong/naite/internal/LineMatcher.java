package io.github.colamong.naite.internal;

import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.BitSet;
import java.util.Deque;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.stream.IntStream;

/**
 * Finds the lines that two texts do not share, with the linear-space algorithm of Eugene W. Myers, "An O(ND) Difference
 * Algorithm and Its Variations" (1986). Lines are given as numbers from 0: equal lines have equal numbers.
 *
 * <p>The search for a place to split a region gives up after a number of steps, which is smaller for very large texts.
 * Then the lines that occur once on each side divide the region, and where that has been done the region is split at the farthest point the search has reached.
 * So the time grows with the length of the texts and not with the number of differences. The result always turns one text
 * into the other. It is the shortest one if the differences are few.
 */
final class LineMatcher {

    /** Up to twice as many changed lines in a region are still found exactly. */
    static final int MAX_STEPS = 256;

    /** Fewer steps save little more time and mark many more lines than necessary. */
    private static final int MIN_STEPS = 32;

    /** Steps times lines. Above it, a text of many short lines would take many seconds. */
    private static final long MAX_WORK = 1L << 26;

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
    record Unmatched(BitSet before, BitSet after) {}

    static Unmatched compare(int[] before, int[] after) {
        return compare(before, after, stepsFor((long) before.length + after.length));
    }

    /** How long to search in texts with so many lines in total: as long as possible, unless they are very large. */
    static int stepsFor(long lines) {
        return Math.clamp(MAX_WORK / Math.max(lines, 1), MIN_STEPS, MAX_STEPS);
    }

    static Unmatched compare(int[] before, int[] after, int maxSteps) {
        LineMatcher matcher = new LineMatcher(before, after, maxSteps);
        matcher.run();
        return new Unmatched(matcher.changedBefore, matcher.changedAfter);
    }

    /**
     * The lines from {@code x} to {@code endX} before, and from {@code y} to {@code endY} after.
     *
     * @param divided whether it is what lies between unique lines; dividing again and again could take quadratic time
     */
    private record Region(int x, int endX, int y, int endY, boolean divided) {}

    /** How many lines on each side belong to the first part of a region. */
    private record Point(int x, int y) {}

    private void run() {
        Deque<Region> regions = new ArrayDeque<>();
        regions.push(new Region(0, before.length, 0, after.length, false));
        while (!regions.isEmpty()) {
            Region region = withoutCommonEnds(regions.pop());
            if (region.x == region.endX || region.y == region.endY) {
                changedBefore.set(region.x, region.endX);
                changedAfter.set(region.y, region.endY);
                continue;
            }
            Optional<Point> meeting = meeting(region);
            if (meeting.isEmpty() && !region.divided) {
                divideAtUniqueLines(region, regions);
                continue;
            }
            Point split = meeting.orElseGet(() -> farthest(region));
            int x = region.x + split.x;
            int y = region.y + split.y;
            regions.push(new Region(x, region.endX, y, region.endY, region.divided));
            regions.push(new Region(region.x, x, region.y, y, region.divided));
        }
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
        return new Region(x, endX, y, endY, region.divided);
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
        return fromStart.x + fromStart.y >= fromEnd.x + fromEnd.y
                ? fromStart
                : new Point(region.endX - region.x - fromEnd.x, region.endY - region.y - fromEnd.y);
    }

    private Point farthest(int[] reached) {
        Point best = new Point(0, 0);
        for (int diagonal = -maxSteps; diagonal <= maxSteps; diagonal++) {
            int x = reached[middle + diagonal];
            if (x != UNREACHABLE && 2 * x - diagonal > best.x + best.y) {
                best = new Point(x, x - diagonal);
            }
        }
        return best;
    }

    /** Pairs up the most lines that occur once on each side and are in the same order, and leaves what is between. */
    private void divideAtUniqueLines(Region region, Deque<Region> regions) {
        Map<Integer, Integer> uniqueAfter = uniqueLines(after, region.y, region.endY);
        Map<Integer, Integer> uniqueBefore = uniqueLines(before, region.x, region.endX);
        int[] candidates = IntStream.range(region.x, region.endX)
                .filter(x -> uniqueBefore.containsKey(before[x]) && uniqueAfter.containsKey(before[x]))
                .toArray();
        int[] partners = Arrays.stream(candidates).map(x -> uniqueAfter.get(before[x])).toArray();
        int endX = region.endX;
        int endY = region.endY;
        int[] chosen = longestIncreasing(partners);
        for (int i = chosen.length - 1; i >= 0; i--) {
            int x = candidates[chosen[i]];
            int y = partners[chosen[i]];
            regions.push(new Region(x + 1, endX, y + 1, endY, true));
            endX = x;
            endY = y;
        }
        regions.push(new Region(region.x, endX, region.y, endY, true));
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
