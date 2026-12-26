package quickstart;

import io.github.colamong.naite.BundleDiff;
import io.github.colamong.naite.Commit;
import io.github.colamong.naite.Naite;
import java.util.Map;
import java.util.UUID;
import org.springframework.boot.CommandLineRunner;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Bean;

@SpringBootApplication
public class Quickstart {

    public static void main(String[] args) {
        SpringApplication.run(Quickstart.class, args).close();
    }

    @Bean
    CommandLineRunner demo(Naite naite) {
        return args -> {
            String bundle = "guide-" + UUID.randomUUID();
            // naite:start
            long v1 = naite.save(bundle, 0, Map.of("guide.md", "Hello\n", "faq.md", "Q&A\n"));
            long v2 = naite.save(bundle, v1, Map.of("guide.md", "Hello, world\n", "faq.md", "Q&A\n"), Commit.by("ada"));

            BundleDiff diff = naite.diff(bundle, v1, v2);
            System.out.println(diff.toUnifiedDiff());

            long v3 = naite.restore(bundle, v1, v2); // v1 is back, as a new version
            System.out.println(naite.read(bundle, v3).documents());
            naite.versions(bundle).forEach(System.out::println);
            // naite:end
            if (v3 != 3 || !naite.read(bundle, v3).documents().equals(naite.read(bundle, v1).documents())) {
                throw new IllegalStateException("the quickstart is broken");
            }
        };
    }
}
