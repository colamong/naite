package io.github.colamong.naite;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import java.net.URI;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import javax.tools.DiagnosticCollector;
import javax.tools.JavaCompiler;
import javax.tools.JavaFileObject;
import javax.tools.SimpleJavaFileObject;
import javax.tools.ToolProvider;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class RetentionTest {

    @Test
    void combinesCountAndAge() {
        Retention retention = Retention.maxVersions(3).andMaxAge(Duration.ofDays(1));

        assertThat(retention.maxVersions()).hasValue(3);
        assertThat(retention.maxAge()).contains(Duration.ofDays(1));
        assertThat(retention).isEqualTo(Retention.maxAge(Duration.ofDays(1)).andMaxVersions(3));
    }

    @Test
    void keepsAMinimumWhateverTheOrder() {
        Duration age = Duration.ofDays(90);
        Retention retention = Retention.maxAge(age).andMinVersions(10).andMaxVersions(100);

        assertThat(retention.minVersions()).hasValue(10);
        assertThat(retention).isEqualTo(Retention.maxVersions(100).andMinVersions(10).andMaxAge(age));
        assertThat(Retention.maxAge(age).minVersions()).isEmpty();
    }

    @Test
    void rejectsAMinimumThatCannotBeKept() {
        assertThatIllegalArgumentException().isThrownBy(() -> Retention.maxVersions(5).andMinVersions(0));
        assertThatIllegalArgumentException()
                .isThrownBy(() -> Retention.maxVersions(5).andMinVersions(10))
                .withMessageContaining("minimum of 10")
                .withMessageContaining("maximum of 5");
        assertThatIllegalArgumentException()
                .isThrownBy(() -> Retention.maxAge(Duration.ofDays(1)).andMinVersions(10).andMaxVersions(5));
        assertThat(Retention.maxVersions(5).andMinVersions(5).minVersions()).hasValue(5);
    }

    /** A static method called on an instance would drop the limit that is already there. */
    @Test
    void doesNotCompileWhenALimitWouldBeDropped(@TempDir Path output) {
        assertThat(compiles("Retention.maxVersions(3).andMaxAge(Duration.ofDays(1))", output)).isTrue();
        assertThat(compiles("Retention.maxVersions(3).maxAge(Duration.ofDays(1))", output)).isFalse();
        assertThat(compiles("Retention.maxAge(Duration.ofDays(1)).maxVersions(3)", output)).isFalse();
    }

    private static boolean compiles(String expression, Path output) {
        String source = "import io.github.colamong.naite.Retention; import java.time.Duration;"
                + "class Caller { Retention retention = " + expression + "; }";
        JavaFileObject file = new SimpleJavaFileObject(URI.create("string:///Caller.java"), JavaFileObject.Kind.SOURCE) {
            @Override
            public CharSequence getCharContent(boolean ignoreEncodingErrors) {
                return source;
            }
        };
        JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        List<String> options = List.of("-classpath", System.getProperty("java.class.path"), "-d", output.toString());
        return compiler.getTask(null, null, new DiagnosticCollector<>(), options, null, List.of(file)).call();
    }

    @Test
    void rejectsLimitsThatWouldKeepNothing() {
        assertThatIllegalArgumentException().isThrownBy(() -> Retention.maxVersions(0));
        assertThatIllegalArgumentException().isThrownBy(() -> Retention.maxAge(Duration.ZERO));
        assertThatIllegalArgumentException().isThrownBy(() -> Retention.maxAge(Duration.ofSeconds(-1)));
        assertThatIllegalArgumentException().isThrownBy(() -> Retention.maxAge(null));
        assertThatIllegalArgumentException().isThrownBy(() -> Retention.maxVersions(1).andMaxAge(null));
    }
}
