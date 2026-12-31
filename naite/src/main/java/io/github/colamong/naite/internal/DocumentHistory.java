package io.github.colamong.naite.internal;

import io.github.colamong.naite.BlamedLine;
import io.github.colamong.naite.VersionInfo;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.stream.IntStream;

/** Follows one document into the past. */
public final class DocumentHistory {

    private static final long FIRST_VERSION = 1;

    /** In place of a line of the blamed document. */
    private static final int GONE = -1;

    private DocumentHistory() {}

    /** Returns at most {@code limit} versions that added, changed or removed the document, newest first. */
    public static List<VersionInfo> changes(HistoryWalk walk, String key, int limit) {
        List<VersionInfo> changes = new ArrayList<>();
        while (changes.size() < limit) {
            VersionInfo version = walk.version();
            byte[] hash = walk.hash(key);
            if (!walk.stepBack()) {
                if (hash != null && version.version() == FIRST_VERSION) {
                    changes.add(version);
                }
                break;
            }
            if (!Arrays.equals(hash, walk.hash(key))) {
                changes.add(version);
            }
        }
        return List.copyOf(changes);
    }

    /** Blames the document in the version where the walk is. Returns nothing if there is no such document. */
    public static Optional<List<BlamedLine>> blame(HistoryWalk walk, String key) {
        if (walk.hash(key) == null) {
            return Optional.empty();
        }
        LinedText blamed = LinedText.of(walk.text(key));
        List<String> lines = blamed.lines(0, blamed.size());
        VersionInfo[] writers = writers(walk, key, blamed);
        return Optional.of(IntStream.range(0, writers.length)
                .mapToObj(i -> new BlamedLine(lines.get(i), Optional.ofNullable(writers[i])))
                .toList());
    }

    /** Returns who wrote each line, or null where nobody knows any more. */
    private static VersionInfo[] writers(HistoryWalk walk, String key, LinedText blamed) {
        VersionInfo[] writers = new VersionInfo[blamed.size()];
        int missing = writers.length;
        LinedText text = blamed;
        int[] became = IntStream.range(0, writers.length).toArray(); // The blamed line for each line of the text.
        while (missing > 0) {
            VersionInfo version = walk.version();
            byte[] hash = walk.hash(key);
            boolean known = walk.stepBack();
            if (!known && version.version() != FIRST_VERSION) {
                break;
            }
            if (!known || walk.hash(key) == null) {
                Arrays.stream(became).filter(line -> line != GONE).forEach(line -> writers[line] = version);
                break;
            }
            if (Arrays.equals(hash, walk.hash(key))) {
                continue;
            }
            LinedText.Difference difference = text.comparedTo(walk.text(key));
            int start = difference.start();
            int end = difference.end();
            int olderEnd = difference.olderEnd();
            Differ.ChangedLines changed = difference.changedLines();
            int[] becameLater = new int[difference.older().size()];
            Arrays.fill(becameLater, start, olderEnd, GONE);
            System.arraycopy(became, 0, becameLater, 0, start);
            System.arraycopy(became, end, becameLater, olderEnd, became.length - end);
            int partner = 0;
            for (int line = start; line < end; line++) {
                if (!changed.after().get(line - start)) {
                    partner = changed.before().nextClearBit(partner);
                    becameLater[start + partner] = became[line];
                    partner++;
                } else if (became[line] != GONE) {
                    writers[became[line]] = version;
                    missing--;
                }
            }
            text = difference.older();
            became = becameLater;
        }
        return writers;
    }
}
