package io.github.colamong.naite.example.langchain4j;

import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.ToolExecutionResultMessage;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.test.mock.MockChatModel;
import io.github.colamong.naite.Changes;
import io.github.colamong.naite.Commit;
import io.github.colamong.naite.Naite;
import io.github.colamong.naite.Snapshot;
import io.github.colamong.naite.example.langchain4j.StoredSkills.Assistant;
import java.io.PrintStream;
import java.util.Map;
import org.postgresql.ds.PGSimpleDataSource;

/**
 * Changes two skills of a running agent and takes one of the changes back. Run it with
 * {@code ./gradlew :example-langchain4j:run}.
 */
public final class SkillsExample {

    private static final String REFUND = """
            ---
            name: refund
            description: Decides whether a customer gets the money back
            ---

            Accept a return within 30 days.
            Read references/exceptions.md before you refuse one.
            """;
    private static final String EXCEPTIONS = """
            # Exceptions

            Damaged goods can be returned at any time.
            """;
    private static final String SHIPPING = """
            ---
            name: shipping
            description: Tells a customer when a parcel arrives
            ---

            Promise delivery within 5 days.
            """;

    private SkillsExample() {}

    public static void main(String[] args) {
        PGSimpleDataSource dataSource = new PGSimpleDataSource();
        dataSource.setUrl(setting("NAITE_TEST_JDBC_URL", "jdbc:postgresql://127.0.0.1:55432/naite"));
        dataSource.setUser(setting("NAITE_TEST_JDBC_USER", "naite"));
        dataSource.setPassword(setting("NAITE_TEST_JDBC_PASSWORD", ""));
        Naite.createSchema(dataSource);
        run(Naite.jdbc(dataSource).build(), System.out);
    }

    private static String setting(String variable, String otherwise) {
        return System.getenv().getOrDefault(variable, otherwise);
    }

    static void run(Naite naite, PrintStream out) {
        long refund = naite.save(
                "refund",
                latestVersion(naite, "refund"),
                Map.of("SKILL.md", REFUND, "references/exceptions.md", EXCEPTIONS),
                Commit.by("Mina").message("Write down the refund policy"));
        long shipping = naite.save("shipping", latestVersion(naite, "shipping"), Map.of("SKILL.md", SHIPPING));
        Assistant assistant = StoredSkills.assistant(modelThatRepeatsTheSkill(), naite, "refund", "shipping");
        out.println("The agent is told:\n" + assistant.chat("refund"));

        long edited = naite.save(
                "refund",
                refund,
                Changes.builder().put("SKILL.md", REFUND.replace("30 days", "3 days")).build(),
                Commit.by("Jonas").message("Shorten the return period"));
        naite.save("shipping", shipping, Map.of("SKILL.md", SHIPPING.replace("5 days", "2 days")));
        out.println("\nJonas changes the skill:\n" + naite.diff("refund", refund, edited).toUnifiedDiff());
        out.println("The same agent is now told:\n" + assistant.chat("refund"));

        naite.restore("refund", refund, edited, Commit.by("Mina").message("Back to 30 days"));
        out.println("\nMina restores this skill only:\n" + assistant.chat("refund"));
        out.println("\nThe other skill keeps its change:\n" + assistant.chat("shipping"));
    }

    private static long latestVersion(Naite naite, String skill) {
        return naite.latest(skill).map(Snapshot::version).orElse(0L);
    }

    /** Stands in for a real model: activates the skill that the message names, and answers with what the skill says. */
    private static ChatModel modelThatRepeatsTheSkill() {
        return MockChatModel.thatResponds(request -> switch (request.messages().getLast()) {
                    case ToolExecutionResultMessage skill -> AiMessage.from(skill.text());
                    case UserMessage message -> AiMessage.from(
                            MockChatModel.toolCall("activate_skill", Map.of("skill_name", message.singleText())));
                    default -> throw new IllegalStateException("neither a question nor a skill");
                })
                .thenRepeats();
    }
}
