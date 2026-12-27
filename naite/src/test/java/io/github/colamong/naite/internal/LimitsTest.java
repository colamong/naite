package io.github.colamong.naite.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatNoException;

import io.github.colamong.naite.Commit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class LimitsTest {

    private static final int MIB = 1024 * 1024;

    @Test
    void encodesTextAsUtf8() {
        assertThat(Limits.documentText("key", "가a")).containsExactly(0xEA, 0xB0, 0x80, 'a');
    }

    @Test
    void rejectsUnpairedSurrogateInsteadOfReplacingIt() {
        for (String broken : new String[] {"a\uD83D", "a\uDE00b", "\uDE00\uD83D", "\uD83D\uD83D\uDE00", "😀\uDE00", "\uD83D가"}) {
            assertThatIllegalArgumentException().isThrownBy(() -> Limits.documentText("key", broken));
            assertThatIllegalArgumentException().isThrownBy(() -> Limits.documentKey(broken));
        }
        assertThat(Limits.documentText("key", "😀a😀")).hasSize(9);
    }

    @Test
    void acceptsDocumentOfExactlySixteenMebibytes() {
        assertThat(Limits.documentText("key", "a".repeat(16 * MIB))).hasSize(16 * MIB);
        assertThatIllegalArgumentException().isThrownBy(() -> Limits.documentText("key", "a".repeat(16 * MIB + 1)));
        assertThatIllegalArgumentException().isThrownBy(() -> Limits.documentText("key", "가".repeat(16 * MIB / 3 + 1)));
    }

    @Test
    void acceptsNulInDocumentText() {
        assertThat(Limits.documentText("key", "a\0b")).containsExactly('a', 0, 'b');
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "a\0b"})
    void rejectsEmptyOrNulNames(String name) {
        assertThatIllegalArgumentException().isThrownBy(() -> Limits.documentKey(name));
        assertThatIllegalArgumentException().isThrownBy(() -> Limits.bundleName(name));
    }

    @Test
    void measuresNamesInUtf8Bytes() {
        assertThatNoException().isThrownBy(() -> Limits.documentKey("가".repeat(341)));
        assertThatIllegalArgumentException().isThrownBy(() -> Limits.documentKey("가".repeat(341) + "ab"));
        assertThatIllegalArgumentException().isThrownBy(() -> Limits.bundleName("a".repeat(1025)));
    }

    @Test
    void rejectsNull() {
        assertThatIllegalArgumentException().isThrownBy(() -> Limits.documentKey(null));
        assertThatIllegalArgumentException().isThrownBy(() -> Limits.documentText("key", null));
        assertThatIllegalArgumentException().isThrownBy(() -> Limits.bundleName(null));
        assertThatIllegalArgumentException().isThrownBy(() -> Limits.commit(null));
    }

    @Test
    void limitsCommitFields() {
        assertThatNoException().isThrownBy(() -> Limits.commit(Commit.none()));
        assertThatNoException().isThrownBy(() -> Limits.commit(Commit.by("").message("m".repeat(8192))));
        assertThatIllegalArgumentException().isThrownBy(() -> Limits.commit(Commit.by("a".repeat(1025))));
        assertThatIllegalArgumentException().isThrownBy(() -> Limits.commit(Commit.none().message("m".repeat(8193))));
        assertThatIllegalArgumentException().isThrownBy(() -> Limits.commit(Commit.by("a\0")));
    }
}
