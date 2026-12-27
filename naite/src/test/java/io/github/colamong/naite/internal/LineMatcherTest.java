package io.github.colamong.naite.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import com.github.difflib.algorithm.myers.MyersDiffWithLinearSpace;
import io.github.colamong.naite.internal.LineMatcher.Unmatched;
import java.util.Arrays;
import java.util.BitSet;
import java.util.List;
import java.util.Random;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

class LineMatcherTest {

    @Test
    void findsTheShortestDifference() {
        Random random = new Random(1);
        for (int round = 0; round < 20_000; round++) {
            int[] before = numbers(random, random.nextInt(40), 1 + random.nextInt(10));
            int[] after = numbers(random, random.nextInt(40), 1 + random.nextInt(10));

            Unmatched unmatched = compare(before, after);

            assertPairsUp(before, after, unmatched);
            assertThat(changes(unmatched))
                    .as("%s to %s", Arrays.toString(before), Arrays.toString(after))
                    .isEqualTo(shortest(before, after));
        }
    }

    @Test
    void pairsUpEqualLinesWhenItGivesUpEarly() {
        Random random = new Random(2);
        for (int round = 0; round < 20_000; round++) {
            int[] before = numbers(random, random.nextInt(60), 1 + random.nextInt(10));
            int[] after = numbers(random, random.nextInt(60), 1 + random.nextInt(10));

            assertPairsUp(before, after, LineMatcher.compare(before, after, 1 + random.nextInt(4)));
        }
    }

    @Test
    void findsTheShortestDifferenceUpToTheLimit() {
        Random random = new Random(3);
        for (int round = 0; round < 50; round++) {
            int[] before = numbers(random, 5000, 40);
            int[] after = before.clone();
            for (int edit = 0; edit < LineMatcher.MAX_STEPS; edit++) {
                after[random.nextInt(after.length)] = random.nextInt(40);
            }
            assertThat(changes(compare(before, after))).isEqualTo(shortest(before, after));
        }
    }

    /** Lines that occur more than once must not count as a place to divide at. */
    @Test
    void needsFewUniqueLinesToFindALargeBlockThatMoved() {
        Random random = new Random(1);
        int[] before = IntStream.range(0, 10_000)
                .map(i -> i % 50 == 0 ? 1000 + i : random.nextInt(50))
                .toArray();
        int[] after = concat(
                Arrays.copyOf(before, 500),
                Arrays.copyOfRange(before, 1100, 8000),
                Arrays.copyOfRange(before, 500, 1100),
                Arrays.copyOfRange(before, 8000, 10_000));

        assertThat(changes(compare(before, after))).isEqualTo(2 * 600);
    }

    @Test
    void searchesLessOnlyInLargeTexts() {
        assertThat(LineMatcher.stepsFor(0)).isEqualTo(256);
        assertThat(LineMatcher.stepsFor(262_144)).isEqualTo(256);
        assertThat(LineMatcher.stepsFor(262_145)).isEqualTo(255);
        assertThat(LineMatcher.stepsFor(1_000_000)).isEqualTo(67);
        assertThat(LineMatcher.stepsFor(2_033_601)).isEqualTo(33);
        assertThat(LineMatcher.stepsFor(2_033_602)).isEqualTo(32);
        assertThat(LineMatcher.stepsFor(2L * Integer.MAX_VALUE)).isEqualTo(32);
    }

    @Test
    void searchesAsLongAsTheNumberOfLinesAllows() {
        Random random = new Random(5);
        int[] before = numbers(random, 500_000, 2);
        int[] after = numbers(random, 500_000, 2);

        Unmatched unmatched = compare(before, after);

        assertPairsUp(before, after, unmatched);
        assertThat(unmatched).isEqualTo(LineMatcher.compare(before, after, 67));
        assertThat(unmatched).isNotEqualTo(LineMatcher.compare(before, after, LineMatcher.MAX_STEPS));
    }

    @Test
    void findsTheShortestDifferenceUpToTwiceTheSteps() {
        Random random = new Random(6);
        for (int round = 0; round < 20_000; round++) {
            int steps = 1 + random.nextInt(8);
            int[] before = numbers(random, random.nextInt(20), 3);
            int[] after = numbers(random, random.nextInt(20), 3);
            int shortest = shortest(before, after);

            Unmatched unmatched = LineMatcher.compare(before, after, steps);

            assertPairsUp(before, after, unmatched);
            if (shortest <= 2 * steps) {
                assertThat(changes(unmatched)).isEqualTo(shortest);
            }
        }
    }

    /** Both walks get equally far here, but only the one from the end cuts off as much on each side. */
    @Test
    void cutsEvenlyWhicheverWalkThatTakes() {
        int[] before = {2, 2, 1, 2, 1, 1, 1, 1, 1, 2, 0, 0};
        int[] after = {1, 2, 0, 2, 2, 2, 2, 1, 0, 1, 1, 1};

        assertThat(changes(LineMatcher.compare(before, after, 2))).isEqualTo(shortest(before, after));
    }

    /** The only line that occurs once has moved from one end to the other. Pairing it up would leave nothing else. */
    @Test
    void keepsRepeatedLinesAroundAUniqueLineThatMoved() {
        for (int changed : new int[] {254, 600, 2000}) {
            for (int kept : new int[] {5000, 131_000}) {
                int[] before = concat(runs(1, 0), runs(kept, 1), runs(changed, 2), runs(1, 3));
                int[] after = concat(runs(1, 2), runs(changed, 3), runs(kept, 1), runs(1, 0));
                int shortest = 2 * (changed + 2); // Everything but the lines 1.

                for (Unmatched unmatched : List.of(
                        compare(before, after),
                        compare(after, before),
                        compare(reversed(before), reversed(after)),
                        compare(reversed(after), reversed(before)))) {
                    assertThat(changes(unmatched)).isLessThanOrEqualTo(2 * shortest);
                }
            }
        }
    }

    @Test
    void keepsRepeatedLinesAroundManyUniqueLinesThatMoved() {
        int[] moved = IntStream.range(10, 2510).toArray();
        int[] before = concat(moved, runs(5000, 1), runs(600, 2));
        int[] after = concat(runs(600, 3), runs(5000, 1), moved);

        int pairingUpWhatMoved = 2 * (5000 + 600);

        assertThat(changes(compare(before, after))).isLessThan(pairingUpWhatMoved);
        assertThat(changes(compare(after, before))).isLessThan(pairingUpWhatMoved);
    }

    @Test
    void pairsUpLongRunsOfTheSameLine() {
        for (int length : new int[] {300, 2000, 10_000}) {
            int[][] blocks = {runs(length, 0), runs(length, 1)};
            int[] before = concat(IntStream.range(0, 12).mapToObj(i -> blocks[i % 2]).toArray(int[][]::new));
            int[] after = concat(IntStream.range(1, 13).mapToObj(i -> blocks[i % 2]).toArray(int[][]::new));

            Unmatched unmatched = compare(before, after);

            assertPairsUp(before, after, unmatched);
            assertThat(changes(unmatched)).isEqualTo(2 * length);
        }
    }

    @Test
    void pairsUpEqualLinesInRunsOfAnyLength() {
        Random random = new Random(7);
        for (int round = 0; round < 20_000; round++) {
            int[] before = randomRuns(random);
            int[] after = randomRuns(random);

            assertPairsUp(before, after, LineMatcher.compare(before, after, 1 + random.nextInt(4)));
        }
    }

    private static int[] randomRuns(Random random) {
        return concat(IntStream.range(0, random.nextInt(8))
                .mapToObj(i -> runs(1 + random.nextInt(12), random.nextInt(4)))
                .toArray(int[][]::new));
    }

    @Test
    void keepsTheLinesAroundALargeBlockThatMoved() {
        int[] before = IntStream.range(0, 20_000).toArray();
        int[] after = IntStream.concat(
                        IntStream.range(0, 100),
                        IntStream.concat(
                                IntStream.range(1100, 10_000),
                                IntStream.concat(IntStream.range(100, 1100), IntStream.range(10_000, 20_000))))
                .toArray();

        Unmatched unmatched = compare(before, after);

        assertPairsUp(before, after, unmatched);
        assertThat(changes(unmatched)).isEqualTo(2000);
    }

    /** Cutting off the ends makes the next line unique, over and over. */
    @Test
    @Timeout(5)
    void doesNotDivideAgainAndAgain() {
        int blocks = 20_000;
        int[] before = new int[3 * blocks];
        int[] after = new int[3 * blocks];
        for (int i = 0; i < blocks; i++) {
            before[3 * i] = after[3 * i] = i + 1;
            before[3 * i + 1] = after[3 * i + 2] = i;
            before[3 * i + 2] = blocks + 1;
            after[3 * i + 1] = blocks + 2;
        }

        assertPairsUp(before, after, compare(before, after));
    }

    /** Only the walk from the end gets through the long run of equal lines, and it must not do so again and again. */
    @Test
    @Timeout(5)
    void doesNotWalkTheSameLinesAgainAndAgain() {
        int run = 200_000;
        int[] before = concat(runs(run, 0), runs(1, 3), runs(run, 1), runs(1, 0));
        int[] after = concat(runs(run, 3), runs(1, 0), runs(run, 1), runs(1, 3));

        Unmatched forwards = compare(before, after);
        Unmatched backwards = compare(reversed(before), reversed(after));

        assertPairsUp(before, after, forwards);
        assertPairsUp(reversed(before), reversed(after), backwards);
        assertThat(without(before, forwards.before())).hasSizeGreaterThanOrEqualTo(run);
        assertThat(without(reversed(before), backwards.before())).hasSizeGreaterThanOrEqualTo(run);
    }

    private static int[] runs(int length, int line) {
        return IntStream.generate(() -> line).limit(length).toArray();
    }

    private static int[] concat(int[]... parts) {
        return Arrays.stream(parts).flatMapToInt(Arrays::stream).toArray();
    }

    private static int[] reversed(int[] lines) {
        return IntStream.range(0, lines.length).map(i -> lines[lines.length - 1 - i]).toArray();
    }

    @Test
    void refusesToSearchWithoutSteps() {
        assertThatIllegalArgumentException().isThrownBy(() -> LineMatcher.compare(new int[] {0}, new int[] {1}, 0));
    }

    @Test
    void staysCloseToTheShortestDifferenceOfUnrelatedTexts() {
        Random random = new Random(4);
        for (int distinct : new int[] {2, 50, 3000}) {
            int[] before = numbers(random, 5000, distinct);
            int[] after = numbers(random, 5000, distinct);

            Unmatched unmatched = compare(before, after);

            assertPairsUp(before, after, unmatched);
            assertThat(changes(unmatched)).as("%d distinct lines", distinct)
                    .isLessThan(shortest(before, after) * 11 / 10);
        }
    }

    private static Unmatched compare(int[] before, int[] after) {
        return LineMatcher.compare(before, after, LineMatcher.stepsFor((long) before.length + after.length));
    }

    /** The lines that are left on both sides have to be the same, in the same order. */
    private static void assertPairsUp(int[] before, int[] after, Unmatched unmatched) {
        assertThat(without(before, unmatched.before())).isEqualTo(without(after, unmatched.after()));
        assertThat(unmatched.before().length()).isLessThanOrEqualTo(before.length);
        assertThat(unmatched.after().length()).isLessThanOrEqualTo(after.length);
    }

    private static int[] without(int[] lines, BitSet changed) {
        return IntStream.range(0, lines.length).filter(i -> !changed.get(i)).map(i -> lines[i]).toArray();
    }

    private static int changes(Unmatched unmatched) {
        return unmatched.before().cardinality() + unmatched.after().cardinality();
    }

    private static int shortest(int[] before, int[] after) {
        List<Integer> source = Arrays.stream(before).boxed().toList();
        List<Integer> target = Arrays.stream(after).boxed().toList();
        return new MyersDiffWithLinearSpace<Integer>()
                .computeDiff(source, target, null).stream()
                        .mapToInt(change -> change.endOriginal - change.startOriginal + change.endRevised - change.startRevised)
                        .sum();
    }

    private static int[] numbers(Random random, int count, int distinct) {
        return random.ints(count, 0, distinct).toArray();
    }
}
