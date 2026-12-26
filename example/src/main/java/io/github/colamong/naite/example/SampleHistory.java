package io.github.colamong.naite.example;

import io.github.colamong.naite.Changes;
import io.github.colamong.naite.Commit;
import io.github.colamong.naite.Naite;
import java.util.Map;

/** Something to look at on the first start. */
final class SampleHistory {

    private SampleHistory() {}

    static void save(Naite naite, String bundle) {
        String onboarding = """
                # First week

                1. Get a laptop and a badge.
                2. Read the review guide.
                3. Ship a small change by Friday.
                """;
        String reviews = """
                # Code review

                - Answer within one working day.
                - Ask, do not order.
                - Two approvals for database changes.
                """;
        String oncall = """
                # On call

                The shift changes on Monday at 10:00.
                Acknowledge a page within 15 minutes.
                """;
        long version = naite.save(
                bundle,
                0,
                Map.of("onboarding.md", onboarding, "reviews.md", reviews),
                Commit.by("Mina").message("Start the handbook"));
        version = naite.save(
                bundle,
                version,
                Changes.builder().put("on-call.md", oncall).build(),
                Commit.by("Jonas").message("Add the on-call rules"));
        version = naite.save(
                bundle,
                version,
                Changes.builder()
                        .put("reviews.md", reviews.replace("one working day", "four working hours"))
                        .put("on-call.md", oncall.replace("15 minutes", "5 minutes") + "Write down what you did.\n")
                        .build(),
                Commit.by("Mina").message("Tighten response times"));
        naite.save(
                bundle,
                version,
                Changes.builder()
                        .put("onboarding.md", onboarding
                                .replace("3. Ship", "4. Ship")
                                .replace("2. Read", "2. Meet your buddy.\n3. Read"))
                        .build(),
                Commit.by("Ravi").message("Introduce buddies"));
    }
}
