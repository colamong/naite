package io.github.colamong.naite.example.langchain4j;

import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.service.AiServices;
import dev.langchain4j.skills.Skill;
import dev.langchain4j.skills.SkillResource;
import dev.langchain4j.skills.Skills;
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
     * Makes the same skill of these files as {@code FileSystemSkillLoader}, which reads them only from a directory. Call
     * it before you save an edit too: a skill that LangChain4j refuses would stop the agent below.
     */
    static Skill toSkill(Map<String, String> files) {
        String markdown = files.get("SKILL.md");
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
