package io.github.colamong.naite.example.langchain4j;

import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.ToolExecutionResultMessage;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.test.mock.MockChatModel;
import io.github.colamong.naite.Commit;
import io.github.colamong.naite.Naite;
import io.github.colamong.naite.example.langchain4j.StoredSkills.Assistant;
import java.io.PrintStream;
import java.util.Map;
import java.util.UUID;
import org.postgresql.ds.PGSimpleDataSource;

/**
 * Changes two skills of a running agent and takes one of the changes back. Run it with
 * {@code ./gradlew :example-langchain4j:run}. Each run adds two small bundles of its own and leaves them there.
 */
public final class SkillsExample {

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
        String run = "example-langchain4j/" + UUID.randomUUID(); // Leaves the bundles of others alone.
        String refund = run + "/refund";
        String shipping = run + "/shipping";
        long good = StoredSkills.save(
                naite, refund, 0, refundFiles("30 days"), Commit.by("Mina").message("Write down the refund policy"));
        long slow = StoredSkills.save(naite, shipping, 0, shippingFiles("5 days"), Commit.by("Mina"));
        Assistant assistant = StoredSkills.assistant(modelThatRepeatsTheSkill(), naite, refund, shipping);
        out.println("The agent is told:\n" + assistant.chat("refund"));

        long bad = StoredSkills.save(
                naite, refund, good, refundFiles("3 days"), Commit.by("Jonas").message("Shorten the return period"));
        StoredSkills.save(naite, shipping, slow, shippingFiles("2 days"), Commit.by("Jonas"));
        out.println("\nJonas changes the skill:\n" + naite.diff(refund, good, bad).toUnifiedDiff());
        out.println("The same agent is now told:\n" + assistant.chat("refund"));

        naite.restore(refund, good, bad, Commit.by("Mina").message("Back to 30 days"));
        out.println("\nMina restores this skill only:\n" + assistant.chat("refund"));
        out.println("\nThe other skill keeps its change:\n" + assistant.chat("shipping"));
    }

    private static Map<String, String> refundFiles(String period) {
        return Map.of("SKILL.md", """
                ---
                name: refund
                description: Decides whether a customer gets the money back
                ---

                Accept a return within %s.
                Read references/exceptions.md before you refuse one.
                """.formatted(period), "references/exceptions.md", """
                # Exceptions

                Damaged goods can be returned at any time.
                """);
    }

    private static Map<String, String> shippingFiles(String period) {
        return Map.of("SKILL.md", """
                ---
                name: shipping
                description: Tells a customer when a parcel arrives
                ---

                Promise delivery within %s.
                """.formatted(period));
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
