package io.github.colamong.naite.internal;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

import java.util.Arrays;
import java.util.Random;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class Utf8Test {

    @ParameterizedTest
    @ValueSource(strings = {"", "a", "plain text that is longer than one block of 32 bytes", "é", "한글", "😀", "a😀b é 한"})
    void decodesText(String text) {
        assertThat(decode(text)).isEqualTo(text);
    }

    @Test
    void decodesEveryCodePoint() {
        StringBuilder all = new StringBuilder();
        for (int codePoint = 0; codePoint <= Character.MAX_CODE_POINT; codePoint++) {
            if (codePoint < Character.MIN_SURROGATE || codePoint > Character.MAX_SURROGATE) {
                all.appendCodePoint(codePoint);
            }
        }
        assertThat(decode(all.toString()).equals(all.toString())).isTrue();
    }

    @Test
    void findsOneWideCharacterAtAnyPosition() {
        for (String wide : new String[] {"é", "한", "😀"}) {
            for (int before = 0; before < 70; before++) {
                for (int after = 0; after < 40; after++) {
                    String text = "x".repeat(before) + wide + "y".repeat(after);
                    assertThat(decode(text)).isEqualTo(text);
                }
            }
        }
    }

    @Test
    void ignoresWhatFollowsInTheBuffer() {
        byte[] buffer = "abc한글 leftovers of a longer document".getBytes(UTF_8);
        assertThat(Utf8.decode(buffer, 3)).isEqualTo("abc");
        assertThat(Utf8.decode(buffer, 6)).isEqualTo("abc한");
    }

    /** Damaged content is reported by the hash check that follows. Decoding must let it get there. */
    @Test
    void damagedBytesDoNotThrow() {
        Random random = new Random(1);
        for (int i = 0; i < 20_000; i++) {
            byte[] bytes = new byte[random.nextInt(80)];
            random.nextBytes(bytes);
            assertThatCode(() -> Utf8.decode(bytes, bytes.length)).doesNotThrowAnyException();
        }
        byte[] cut = "한😀".getBytes(UTF_8);
        for (int length = 0; length < cut.length; length++) {
            byte[] part = Arrays.copyOf(cut, length);
            assertThatCode(() -> Utf8.decode(part, part.length)).doesNotThrowAnyException();
        }
    }

    private static String decode(String text) {
        byte[] bytes = text.getBytes(UTF_8);
        return Utf8.decode(bytes, bytes.length);
    }
}
