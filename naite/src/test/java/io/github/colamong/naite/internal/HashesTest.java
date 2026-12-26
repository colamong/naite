package io.github.colamong.naite.internal;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;

class HashesTest {

    private static final byte[] ONE = Hashes.document(new byte[] {1});
    private static final byte[] TWO = Hashes.document(new byte[] {2});

    @Test
    void documentHashIsSha256() {
        assertThat(HexFormat.of().formatHex(Hashes.document("abc".getBytes(StandardCharsets.UTF_8))))
                .isEqualTo("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad");
    }

    /** U+FFFD sorts after an emoji as UTF-16 but before it as UTF-8. */
    @Test
    void stateHashDoesNotDependOnMapOrder() {
        assertThat("\uFFFD".compareTo("😀")).isPositive();
        Map<String, byte[]> forward = new LinkedHashMap<>();
        forward.put("\uFFFD", ONE);
        forward.put("😀", TWO);
        Map<String, byte[]> backward = new LinkedHashMap<>();
        backward.put("😀", TWO);
        backward.put("\uFFFD", ONE);

        assertThat(Hashes.state(forward)).isEqualTo(Hashes.state(backward));
        assertThat(Hashes.KEY_ORDER.compare("\uFFFD", "😀")).isNegative();
    }

    @Test
    void stateHashSeparatesKeysFromEachOther() {
        assertThat(Hashes.state(Map.of("ab", ONE, "c", TWO))).isNotEqualTo(Hashes.state(Map.of("a", ONE, "bc", TWO)));
        assertThat(Hashes.state(Map.of("a", ONE))).isNotEqualTo(Hashes.state(Map.of("a", TWO)));
        assertThat(Hashes.state(Map.of())).hasSize(32);
    }
}
