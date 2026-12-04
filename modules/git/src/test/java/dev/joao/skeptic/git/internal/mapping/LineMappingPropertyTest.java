package dev.joao.skeptic.git.internal.mapping;

import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.cli.ProcessRunners;
import dev.joao.skeptic.core.git.GitObjects;
import dev.joao.skeptic.core.git.LineMapper;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.LineRange;
import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.testing.RepoSpec;
import dev.joao.skeptic.git.GitModule;
import dev.joao.skeptic.git.internal.RepoBuilder;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Random;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Property tests for line mapping: mapping unchanged lines should preserve their content, and
 * mapping with no changes should be the identity.
 */
class LineMappingPropertyTest {
    @TempDir
    Path tempDir;

    @Test
    void identityWhenNoChanges() throws IOException, InterruptedException {
        String content = generateContent(50);
        RepoSpec spec = RepoSpec.builder()
                .commit("base", List.of(), Map.of("file.txt", content))
                .commit("head", List.of("base"), Map.of("file.txt", content))
                .build();

        Built built = build(spec);

        // Every line should map to itself
        for (int line = 1; line <= 50; line++) {
            LineMapper.MappedRange result = built.lines
                    .map(RepoPath.of("file.txt"), LineRange.line(line), built.shas.get("base"), built.shas.get("head"))
                    .orElseThrow();
            assertThat(result.lines()).isEqualTo(LineRange.line(line));
        }
    }

    @RepeatedTest(10)
    void unchangedLinesMapsToSameText() throws IOException, InterruptedException {
        Random random = new Random(System.nanoTime());
        List<String> lines = new ArrayList<>();
        for (int i = 0; i < 30; i++) {
            lines.add("line " + i + " with some content");
        }

        // Make random edits
        List<String> edited = new ArrayList<>(lines);
        int numEdits = 3 + random.nextInt(5);
        for (int i = 0; i < numEdits; i++) {
            int idx = random.nextInt(edited.size());
            if (random.nextBoolean()) {
                // Delete
                edited.remove(idx);
            } else {
                // Modify
                edited.set(idx, "CHANGED: " + edited.get(idx));
            }
        }

        String baseContent = String.join("\n", lines) + "\n";
        String headContent = String.join("\n", edited) + "\n";

        RepoSpec spec = RepoSpec.builder()
                .commit("base", List.of(), Map.of("file.txt", baseContent))
                .commit("head", List.of("base"), Map.of("file.txt", headContent))
                .build();

        Built built = build(spec);

        // For each unchanged line, check that it maps to the same text
        for (int baseLine = 1; baseLine <= lines.size(); baseLine++) {
            String baseText = lines.get(baseLine - 1);
            var mapped = built.lines.map(
                    RepoPath.of("file.txt"), LineRange.line(baseLine), built.shas.get("base"), built.shas.get("head"));

            if (mapped.isPresent()) {
                int headLine = mapped.get().lines().start();
                byte[] blob = built.objects
                        .blob(built.shas.get("head"), RepoPath.of("file.txt"))
                        .orElseThrow();
                String headContent2 = new String(blob, StandardCharsets.UTF_8);
                String headText = headContent2.split("\n", -1)[headLine - 1];

                assertThat(headText)
                        .as("Line %d at base should map to same text at head", baseLine)
                        .isEqualTo(baseText);
            }
        }
    }

    @RepeatedTest(5)
    void mappingRangePreservesConsecutiveness() throws IOException, InterruptedException {
        Random random = new Random(System.nanoTime());
        List<String> lines = new ArrayList<>();
        for (int i = 0; i < 40; i++) {
            lines.add("line " + i);
        }

        // Make a few edits far from the range we'll test
        List<String> edited = new ArrayList<>(lines);
        edited.remove(0); // Remove first line
        edited.remove(edited.size() - 1); // Remove last line
        edited.set(5, "CHANGED");

        String baseContent = String.join("\n", lines) + "\n";
        String headContent = String.join("\n", edited) + "\n";

        RepoSpec spec = RepoSpec.builder()
                .commit("base", List.of(), Map.of("file.txt", baseContent))
                .commit("head", List.of("base"), Map.of("file.txt", headContent))
                .build();

        Built built = build(spec);

        // Map a range of unchanged lines (lines 10-15 at base)
        LineRange range = LineRange.of(10, 15);
        var mapped = built.lines.map(RepoPath.of("file.txt"), range, built.shas.get("base"), built.shas.get("head"));

        assertThat(mapped).isPresent();
        assertThat(mapped.get().lines().length()).isEqualTo(range.length());
    }

    private String generateContent(int lines) {
        List<String> list = new ArrayList<>();
        for (int i = 1; i <= lines; i++) {
            list.add("line " + i + " content");
        }
        return String.join("\n", list) + "\n";
    }

    private record Built(GitObjects objects, LineMapper lines, Map<String, CommitSha> shas) {}

    private Built build(RepoSpec spec) throws IOException, InterruptedException {
        Path repoPath = tempDir.resolve("repo-" + System.nanoTime());
        Map<String, CommitSha> shas = RepoBuilder.at(repoPath).build(spec);

        GitModule module = new GitModule(ProcessRunners.jdk());
        return new Built(module.objects(repoPath), module.lines(repoPath), shas);
    }
}
