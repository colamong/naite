package io.github.colamong.naite.example.langchain4j;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import dev.langchain4j.data.message.SystemMessage;
import dev.langchain4j.data.message.ToolExecutionResultMessage;
import dev.langchain4j.skills.FileSystemSkillLoader;
import dev.langchain4j.skills.Skill;
import dev.langchain4j.test.mock.MockChatModel;
import io.github.colamong.naite.Changes;
import io.github.colamong.naite.Commit;
import io.github.colamong.naite.Naite;
import io.github.colamong.naite.TestDatabase;
import io.github.colamong.naite.VersionInfo;
import io.github.colamong.naite.example.langchain4j.StoredSkills.Assistant;
import io.github.colamong.naite.jdbc.PostgresStorage;
import io.github.colamong.naite.spi.BundleStorage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.junit.jupiter.api.io.TempDir;

class StoredSkillsTest {

    @RegisterExtension
    static final TestDatabase DATABASE = new TestDatabase();

    private static Naite naite;

    @BeforeAll
    static void createTables() {
        Naite.createSchema(DATABASE.dataSource());
        naite = Naite.jdbc(DATABASE.dataSource()).build();
    }

    private static String skillFile(String name, String description, String instructions) {
        return "---\nname: " + name + "\ndescription: " + description + "\n---\n\n" + instructions + "\n";
    }

    @Test
    void readsTheSameSkillAsLangChain4jDoesFromADirectory(@TempDir Path directory) throws IOException {
        Map<String, String> files = Map.of(
                "SKILL.md", """
                        ---
                        name: invoices
                        description:
                          - "Checks invoices: totals, taxes & dates"
                          - Checks nothing else
                        license: Apache-2.0
                        metadata:
                          author: ada
                        ---

                        # Invoices

                        Read `references/taxes.md` first.

                        ---

                        Then add up the lines.
                        """,
                "references/taxes.md", "# Taxes\n\n| Country | Rate |\n|---|---|\n| DE | 19 % |\n",
                "assets/template.html", "<p>{{total}} 원</p>\n",
                "references/todo.md", "",
                "references/SKILL.md", "# The skill of something else\n",
                "scripts/check.py", "print('ok')\n");
        for (Map.Entry<String, String> file : files.entrySet()) {
            Path path = directory.resolve(file.getKey());
            Files.createDirectories(path.getParent());
            Files.writeString(path, file.getValue());
        }
        Skill expected = FileSystemSkillLoader.loadSkill(directory);

        naite.save("invoices", 0, files);
        Skill stored = StoredSkills.toSkill(naite.latest("invoices").orElseThrow().documents());

        assertThat(stored.name()).isEqualTo(expected.name()).isEqualTo("invoices");
        assertThat(stored.description()).isEqualTo(expected.description()).endsWith("taxes & dates");
        assertThat(stored.content()).isEqualTo(expected.content()).startsWith("# Invoices").endsWith("the lines.");
        assertThat(stored.resources()).hasSize(2).hasSameElementsAs(expected.resources());
    }

    @Test
    void anEditThatLangChain4jWouldRefuseChangesNothing() {
        long good = StoredSkills.save(
                naite, "greet", 0, Map.of("SKILL.md", skillFile("greet", "Says hello", "Say hello.")), Commit.none());
        StoredSkills.save(
                naite, "leave", 0, Map.of("SKILL.md", skillFile("leave", "Says goodbye", "Say bye.")), Commit.none());

        assertThat(refusal(Map.of("SKILL.md", skillFile("greet", "", "Say hello.")), good)).contains("description");
        assertThat(refusal(Map.of("SKILL.md", ""), good)).contains("front matter");
        assertThat(refusal(Map.of("SKILL.md", "\n" + skillFile("greet", "Says hello", "Say hello.")), good))
                .contains("front matter");
        assertThat(refusal(Map.of("notes.md", "Say hello.\n"), good)).contains("SKILL.md");

        assertThat(naite.versions("greet")).hasSize(1);
        MockChatModel model = MockChatModel.thatCallsTool("activate_skill", Map.of("skill_name", "leave"))
                .thenResponds("one")
                .thenCallsTool("activate_skill", Map.of("skill_name", "greet"))
                .thenResponds("two");
        Assistant assistant = StoredSkills.assistant(model, naite, "greet", "leave");
        assistant.chat("Hello");
        assertThat(toolResult(model)).isEqualTo("Say bye.");
        assistant.chat("Hello");
        assertThat(toolResult(model)).isEqualTo("Say hello.");
    }

    private static String refusal(Map<String, String> files, long expectedVersion) {
        return catchThrowableOfType(
                        IllegalArgumentException.class,
                        () -> StoredSkills.save(naite, "greet", expectedVersion, files, Commit.none()))
                .getMessage();
    }

    @Test
    void anAgentThatKeepsRunningSeesEveryNewVersion() {
        long first = naite.save("returns", 0, Map.of(
                "SKILL.md", skillFile("returns", "Takes goods back", "See rules.md."), "rules.md", "30 days\n"));
        MockChatModel model = MockChatModel.thatCallsTool("activate_skill", Map.of("skill_name", "returns"))
                .thenResponds("one")
                .thenCallsTool("read_skill_resource", Map.of("skill_name", "returns", "relative_path", "rules.md"))
                .thenResponds("two")
                .thenCallsTool("read_skill_resource", Map.of("skill_name", "returns", "relative_path", "rules.md"))
                .thenResponds("three");
        Assistant assistant = StoredSkills.assistant(model, naite, "returns");

        assistant.chat("Hello");
        assertThat(systemMessage(model)).contains("<name>returns</name>", "Takes goods back");
        assertThat(toolResult(model)).isEqualTo("See rules.md.");

        long second = naite.save("returns", first, Changes.builder()
                .put("SKILL.md", skillFile("returns", "Refuses {{all}} goods", "See rules.md."))
                .put("rules.md", "3 days\n")
                .build());
        assistant.chat("Hello");
        assertThat(systemMessage(model)).contains("Refuses {{all}} goods");
        assertThat(toolResult(model)).isEqualTo("3 days\n");

        naite.restore("returns", first, second);
        assistant.chat("Hello");
        assertThat(systemMessage(model)).contains("Takes goods back");
        assertThat(toolResult(model)).isEqualTo("30 days\n");
    }

    @Test
    void aMessageSeesOneVersionOfASkillEvenIfSomeoneSavesMeanwhile() {
        String bundle = "parcels";
        long first = naite.save(bundle, 0, Map.of("SKILL.md", skillFile(bundle, "Old summary", "Old text")));
        Runnable edit = () ->
                naite.save(bundle, first, Map.of("SKILL.md", skillFile(bundle, "New summary", "New text")));
        MockChatModel model = MockChatModel.thatCallsTool("activate_skill", Map.of("skill_name", bundle))
                .thenResponds("one")
                .thenCallsTool("activate_skill", Map.of("skill_name", bundle))
                .thenResponds("two");
        Assistant assistant = StoredSkills.assistant(model, naiteThatRunsAfterItsFirstRead(edit), bundle);

        assistant.chat("Hello");
        assertThat(naite.versions(bundle)).hasSize(2);
        assertThat(systemMessage(model)).contains("Old summary");
        assertThat(toolResult(model)).isEqualTo("Old text");

        assistant.chat("Hello");
        assertThat(systemMessage(model)).contains("New summary");
        assertThat(toolResult(model)).isEqualTo("New text");
    }

    private static Naite naiteThatRunsAfterItsFirstRead(Runnable work) {
        BundleStorage storage = new PostgresStorage(DATABASE.dataSource());
        AtomicBoolean done = new AtomicBoolean();
        return Naite.using((BundleStorage) Proxy.newProxyInstance(
                        BundleStorage.class.getClassLoader(),
                        new Class<?>[] {BundleStorage.class},
                        (proxy, method, args) -> {
                            Object result = method.invoke(storage, args);
                            if (method.getName().equals("load") && done.compareAndSet(false, true)) {
                                work.run();
                            }
                            return result;
                        }))
                .build();
    }

    private static String systemMessage(MockChatModel model) {
        return ((SystemMessage) model.lastRequest().messages().getFirst()).text();
    }

    private static String toolResult(MockChatModel model) {
        return ((ToolExecutionResultMessage) model.lastRequest().messages().getLast()).text();
    }

    @Test
    void theExampleRestoresOneSkillAndLeavesTheOtherAlone() {
        naite.save("refund", 0, Map.of("mine.md", "Keep this.\n"));
        naite.save("shipping", 0, Map.of("mine.md", "Keep this too.\n"));

        ByteArrayOutputStream printed = new ByteArrayOutputStream();
        SkillsExample.run(naite, new PrintStream(printed, true, StandardCharsets.UTF_8));

        assertThat(printed.toString(StandardCharsets.UTF_8))
                .containsSubsequence(
                        "within 30 days",
                        "-Accept a return within 30 days.",
                        "+Accept a return within 3 days.",
                        "within 3 days",
                        "within 30 days",
                        "within 2 days");
        assertThat(naite.versions("refund")).hasSize(1);
        assertThat(naite.versions("shipping")).hasSize(1);
        String refund = bundleOfTheExample("/refund");
        assertThat(naite.diff(refund, 1, 3).changes()).isEmpty();
        assertThat(naite.versions(refund)).extracting(VersionInfo::version).containsExactly(3L, 2L, 1L);
        assertThat(naite.versions(bundleOfTheExample("/shipping")))
                .extracting(VersionInfo::version)
                .containsExactly(2L, 1L);

        SkillsExample.run(naite, new PrintStream(new ByteArrayOutputStream(), true, StandardCharsets.UTF_8));
        assertThat(naite.versions(refund)).hasSize(3);
        assertThat(naite.bundles()).filteredOn(name -> name.endsWith("/refund")).hasSize(2);
    }

    private static String bundleOfTheExample(String ending) {
        return naite.bundles().stream().filter(name -> name.endsWith(ending)).findFirst().orElseThrow();
    }
}
