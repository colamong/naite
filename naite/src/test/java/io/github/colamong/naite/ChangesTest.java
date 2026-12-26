package io.github.colamong.naite;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import org.junit.jupiter.api.Test;

class ChangesTest {

    @Test
    void keepsPutsAndRemovals() {
        Changes changes = Changes.builder().put("a", "1").remove("b").build();

        assertThat(changes.puts()).containsExactly(java.util.Map.entry("a", "1"));
        assertThat(changes.removals()).containsExactly("b");
    }

    @Test
    void rejectsNamingAKeyTwice() {
        assertThatIllegalArgumentException().isThrownBy(() -> Changes.builder().put("a", "1").remove("a"));
        assertThatIllegalArgumentException().isThrownBy(() -> Changes.builder().remove("a").put("a", "1"));
        assertThatIllegalArgumentException().isThrownBy(() -> Changes.builder().put("a", "1").put("a", "2"));
    }

    @Test
    void rejectsNull() {
        assertThatIllegalArgumentException().isThrownBy(() -> Changes.builder().put(null, "1"));
        assertThatIllegalArgumentException().isThrownBy(() -> Changes.builder().put("a", null));
        assertThatIllegalArgumentException().isThrownBy(() -> Changes.builder().remove(null));
    }

    @Test
    void isNotAffectedByReusingTheBuilder() {
        Changes.Builder builder = Changes.builder().put("a", "1");
        Changes changes = builder.build();
        builder.put("b", "2");

        assertThat(changes.puts()).containsOnlyKeys("a");
    }
}
