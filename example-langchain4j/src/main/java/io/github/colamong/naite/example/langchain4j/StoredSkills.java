package io.github.colamong.naite.example.langchain4j;

import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.service.AiServices;
import dev.langchain4j.skills.Skill;
import dev.langchain4j.skills.SkillResource;
import dev.langchain4j.skills.Skills;
import io.github.colamong.naite.Commit;
import io.github.colamong.naite.Naite;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.commonmark.ext.front.matter.YamlFrontMatterExtension;
import org.commonmark.ext.front.matter.YamlFrontMatterVisitor;
import org.commonmark.parser.Parser;

/** Skills of a LangChain4j agent that are kept in naite: a bundle for each skill, with its files as the documents. */
final class StoredSkills {

    interface Assistant {
        String chat(String message);
    }

    private static final Parser PARSER =
            Parser.builder().extensions(List.of(YamlFrontMatterExtension.create())).build();

    private StoredSkills() {}

    /**
     * Makes the same skill of these files as {@code FileSystemSkillLoader}, which reads them only from a directory. The
     * keys are paths as a directory listing would show them, such as {@code references/rules.md}.
     *
     * @throws IllegalArgumentException if LangChain4j refuses the skill, for example because it has no description
     */
    static Skill toSkill(Map<String, String> files) {
        String markdown = files.getOrDefault("SKILL.md", "");
        if (!markdown.startsWith("---")) {
            throw new IllegalArgumentException("a skill needs a SKILL.md that starts with its front matter");
        }
        YamlFrontMatterVisitor frontMatter = new YamlFrontMatterVisitor();
        PARSER.parse(markdown).accept(frontMatter);
        Map<String, List<String>> header = frontMatter.getData();
        return Skill.builder()
                .name(header.getOrDefault("name", List.of()).stream().findFirst().orElse(null))
                .description(header.getOrDefault("description", List.of()).stream().findFirst().orElse(null))
                .content(List.of(markdown.split("\n---", 2)).getLast().trim())
                .resources(files.entrySet().stream()
                        .filter(file -> !Path.of(file.getKey()).endsWith("SKILL.md"))
                        .filter(file -> !Path.of(file.getKey()).startsWith("scripts"))
                        .filter(file -> !file.getValue().trim().isEmpty())
                        .map(file -> SkillResource.builder().relativePath(file.getKey()).content(file.getValue()).build())
                        .toList())
                .build();
    }

    /**
     * Saves all files of a skill, but only if LangChain4j accepts them. One skill that it refuses would stop the agent,
     * whatever the message is about.
     */
    static long save(Naite naite, String bundle, long expectedVersion, Map<String, String> files, Commit commit) {
        toSkill(files);
        return naite.save(bundle, expectedVersion, files, commit);
    }

    /**
     * Makes an agent that reads the latest version of each skill once for each message, so that a save or a restore
     * counts from the next message on. The skills are read one after another, so two that were saved together may differ
     * for one message. What a chat memory holds from an older version stays there.
     */
    static Assistant assistant(ChatModel model, Naite naite, String... bundles) {
        return message -> {
            Skills skills = Skills.from(Stream.of(bundles)
                    .map(bundle -> toSkill(naite.latest(bundle).orElseThrow().documents()))
                    .toList());
            return AiServices.builder(Assistant.class)
                    .chatModel(model)
                    // Not systemMessage(...), which would take {{this}} in a description for a variable.
                    .systemMessageTransformer(none -> "If one of these skills fits the message, activate it first:\n"
                            + skills.formatAvailableSkills())
                    .toolProvider(skills.toolProvider())
                    .build()
                    .chat(message);
        };
    }
}
