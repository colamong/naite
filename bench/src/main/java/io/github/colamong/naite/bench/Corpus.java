package io.github.colamong.naite.bench;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.BufferedInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/** The real history of a directory of documents, oldest version first. */
record Corpus(int id, String name, List<Map<String, String>> versions) {

    private static final Path SOURCES = Path.of("bench", "corpora.json");
    private static final Path DOWNLOADS = Path.of("bench", "data");
    private static final List<String> DOCUMENTS = List.of("*.md", "*.mdx", "*.adoc");

    /** One line of corpora.json. An empty path means the whole repository. */
    record Source(int id, String repository, String path, String commit, int versions) {

        String repositoryName() {
            return repository.substring(repository.lastIndexOf('/') + 1).replace(".git", "");
        }
    }

    static List<Corpus> load(Set<Integer> ids) {
        try {
            Source[] sources = new ObjectMapper().readValue(SOURCES.toFile(), Source[].class);
            return Arrays.stream(sources).filter(source -> ids.contains(source.id())).map(Corpus::load).toList();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    static Corpus load(int id) {
        return load(Set.of(id)).getFirst();
    }

    private static Corpus load(Source source) {
        Path repository = repository(source);
        List<String> log = new ArrayList<>(List.of(
                "log", "--first-parent", "--format=%H", "-n", String.valueOf(source.versions()), source.commit(), "--"));
        if (source.path().isEmpty()) {
            log.addAll(DOCUMENTS);
        } else {
            log.add(source.path());
        }
        List<String> commits = git(repository, log).lines().toList().reversed();
        // Document names and blob ids of each version. The order of parallel results is kept.
        List<Map<String, String>> trees =
                commits.parallelStream().map(commit -> tree(repository, commit, source.path())).toList();
        Map<String, String> texts = texts(repository, trees);
        List<Map<String, String>> versions = trees.stream()
                .map(tree -> {
                    Map<String, String> state = new LinkedHashMap<>();
                    tree.forEach((path, blob) -> state.put(path, texts.get(blob)));
                    return state;
                })
                .toList();
        return new Corpus(source.id(), source.repositoryName() + "/" + source.path(), versions);
    }

    /** The keys whose text differs from the version before, including removed ones. Version 0 is all new. */
    Set<String> changedKeys(int index) {
        return changedKeys(index == 0 ? Map.of() : versions.get(index - 1), versions.get(index));
    }

    static Set<String> changedKeys(Map<String, String> before, Map<String, String> after) {
        Set<String> keys = new LinkedHashSet<>(before.keySet());
        keys.addAll(after.keySet());
        keys.removeIf(key -> Objects.equals(before.get(key), after.get(key)));
        return keys;
    }

    static long bytes(Map<String, String> state) {
        return state.values().stream().mapToLong(text -> text.getBytes(StandardCharsets.UTF_8).length).sum();
    }

    private static Path repository(Source source) {
        Path download = DOWNLOADS.resolve(source.repositoryName());
        if (!Files.isDirectory(download)) {
            git(Path.of("."), List.of("clone", "--quiet", "--bare", "--single-branch", "--no-tags", source.repository(), download.toString()));
        }
        return download;
    }

    private static Map<String, String> tree(Path repository, String commit, String path) {
        List<String> command = new ArrayList<>(List.of("ls-tree", "-r", "-z", commit));
        if (!path.isEmpty()) {
            command.addAll(List.of("--", path));
        }
        Map<String, String> blobs = new LinkedHashMap<>();
        for (String entry : git(repository, command).split("\0")) {
            String[] parts = entry.split("[ \t]", 4); // mode, type, blob, path
            if (parts.length == 4 && DOCUMENTS.stream().anyMatch(suffix -> parts[3].endsWith(suffix.substring(1)))) {
                blobs.put(parts[3], parts[2]);
            }
        }
        return blobs;
    }

    private static Map<String, String> texts(Path repository, List<Map<String, String>> trees) {
        List<String> blobs = List.copyOf(
                trees.stream().flatMap(tree -> tree.values().stream()).collect(Collectors.toCollection(HashSet::new)));
        Map<String, String> texts = new HashMap<>();
        try {
            Process git = start(repository, List.of("cat-file", "--batch"));
            Thread writer = Thread.ofVirtual().start(() -> {
                try (OutputStream in = git.getOutputStream()) {
                    in.write((String.join("\n", blobs) + "\n").getBytes(StandardCharsets.US_ASCII));
                } catch (IOException e) {
                    throw new UncheckedIOException(e);
                }
            });
            try (DataInputStream out = new DataInputStream(new BufferedInputStream(git.getInputStream()))) {
                for (String blob : blobs) {
                    StringBuilder header = new StringBuilder(); // "<blob> blob <size>"
                    for (int c = out.read(); c != '\n'; c = out.read()) {
                        header.append((char) c);
                    }
                    byte[] text = new byte[Integer.parseInt(header.substring(header.lastIndexOf(" ") + 1))];
                    out.readFully(text);
                    out.readByte();
                    texts.put(blob, new String(text, StandardCharsets.UTF_8));
                }
            }
            writer.join();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
        return texts;
    }

    static String git(Path directory, List<String> arguments) {
        try {
            Process git = start(directory, arguments);
            String output = new String(git.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            if (git.waitFor() != 0) {
                throw new IllegalStateException("git failed: " + arguments);
            }
            return output;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
    }

    private static Process start(Path directory, List<String> arguments) throws IOException {
        List<String> command = new ArrayList<>(List.of("git", "--no-pager", "-C", directory.toString()));
        command.addAll(arguments);
        return new ProcessBuilder(command).redirectError(ProcessBuilder.Redirect.INHERIT).start();
    }
}
