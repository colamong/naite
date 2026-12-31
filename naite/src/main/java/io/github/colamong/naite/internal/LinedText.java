package io.github.colamong.naite.internal;

import java.util.Arrays;
import java.util.List;
import java.util.stream.IntStream;

/**
 * UTF-8 text that knows where its lines start.
 *
 * <p>Two versions of a document mostly differ in a few places. So the lines that they share at both ends are found by
 * comparing bytes, and only what is between is taken apart. The result is the same as without this shortcut.
 */
final class LinedText {

    private static final byte LINE_FEED = '\n';

    private final byte[] raw;
    private final int[] starts;

    private LinedText(byte[] raw, int[] starts) {
        this.raw = raw;
        this.starts = starts;
    }

    static LinedText of(byte[] raw) {
        return new LinedText(raw, starts(raw, 0, raw.length));
    }

    /** Returns where the lines start in a part that starts with a line and ends with one. */
    private static int[] starts(byte[] raw, int from, int to) {
        IntStream.Builder starts = IntStream.builder();
        for (int i = from; i < to; i++) {
            if (i == from || raw[i - 1] == LINE_FEED) {
                starts.add(i);
            }
        }
        return starts.build().toArray();
    }

    /** The number of lines. */
    int size() {
        return starts.length;
    }

    List<String> lines(int from, int to) {
        byte[] part = Arrays.copyOfRange(raw, startOf(from), startOf(to));
        return Differ.split(Utf8.decode(part, part.length));
    }

    /** After the last line comes the end of the text. */
    private int startOf(int line) {
        return line == starts.length ? raw.length : starts[line];
    }

    private static boolean canStartLine(byte[] raw, int position) {
        return position == 0 || raw[position - 1] == LINE_FEED;
    }

    /**
     * Two texts and the lines between those that they share at both ends.
     *
     * @param start the first line of that part in both texts
     * @param end the line after that part in the newer text
     * @param olderEnd the line after that part in the older text
     */
    record Difference(LinedText newer, LinedText older, int start, int end, int olderEnd) {

        /** Counted from {@link #start}. */
        Differ.ChangedLines changedLines() {
            return Differ.changedLines(
                    older.lines(start, olderEnd), newer.lines(start, end), (long) older.size() + newer.size());
        }
    }

    /** Compares this text with an older one. */
    Difference comparedTo(byte[] older) {
        int start = sharedStart(older);
        int from = startOf(start);
        int end = sharedEnd(older, from);
        int shift = older.length - raw.length;

        int[] between = starts(older, from, startOf(end) + shift);
        int olderEnd = start + between.length;
        int[] olderStarts = Arrays.copyOf(starts, olderEnd + starts.length - end);
        System.arraycopy(between, 0, olderStarts, start, between.length);
        for (int line = end; line < starts.length; line++) {
            olderStarts[olderEnd + line - end] = starts[line] + shift;
        }
        return new Difference(this, new LinedText(older, olderStarts), start, end, olderEnd);
    }

    /** How many lines both texts start with. */
    private int sharedStart(byte[] older) {
        int mismatch = Arrays.mismatch(raw, older);
        int same = mismatch < 0 ? raw.length : mismatch;
        if (same == raw.length && canStartLine(raw, same)) {
            return starts.length;
        }
        int line = Arrays.binarySearch(starts, same);
        return line >= 0 ? line : -line - 2; // The line that the position is in.
    }

    /** The first of the lines that both texts end with. */
    private int sharedEnd(byte[] older, int from) {
        int most = Math.min(raw.length, older.length) - from;
        int same = 0;
        while (same < most && raw[raw.length - 1 - same] == older[older.length - 1 - same]) {
            same++;
        }
        int line = Arrays.binarySearch(starts, raw.length - same);
        if (line < 0) {
            return -line - 1; // The next line.
        }
        return canStartLine(older, older.length - same) ? line : line + 1;
    }
}
