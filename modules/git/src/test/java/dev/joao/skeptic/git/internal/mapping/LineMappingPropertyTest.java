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
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Random;
import java.util.TreeMap;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Property tests for line mapping over real git: random deletions, modifications and insertions, with the expected
 * mapping known from how each edit was made. The seed is printed and can be fixed with
 * {@code -Dskeptic.mapping.seed}.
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

    /**
     * A random edit of a file whose every line is unique: deletions, modifications and insertions, at the top and
     * bottom too. {@code origin.get(j)} is the base index of head line {@code j}, or -1 for a new line. With unique
     * lines in their original order, the surviving lines are exactly the longest common subsequence, so any minimal
     * diff keeps them all and the expected mapping is known exactly.
     */
    private record Edit(List<String> base, List<String> head, List<Integer> origin) {
        static Edit random(Random random, String file, int size) {
            List<String> base = new ArrayList<>();
            for (int i = 0; i < size; i++) {
                base.add(file + " base " + i);
            }
            List<String> head = new ArrayList<>(base);
            List<Integer> origin = new ArrayList<>();
            for (int i = 0; i < size; i++) {
                origin.add(i);
            }
            int edits = 1 + random.nextInt(6);
            for (int e = 0; e < edits; e++) {
                int kind = random.nextInt(3);
                if (kind == 0 && head.size() > 1) {
                    int at = random.nextInt(head.size());
                    head.remove(at);
                    origin.remove(at);
                } else if (kind == 1) {
                    int at = random.nextInt(head.size());
                    head.set(at, file + " changed " + e);
                    origin.set(at, -1);
                } else {
                    // insert anywhere, including before the first and after the last line
                    int at = random.nextInt(head.size() + 1);
                    head.add(at, file + " inserted " + e);
                    origin.add(at, -1);
                }
            }
            return new Edit(base, head, origin);
        }

        /** The 1-based head line of 1-based base line {@code line}, or empty if it was changed or removed. */
        Optional<Integer> expected(int line) {
            int j = origin.indexOf(line - 1);
            return j < 0 ? Optional.empty() : Optional.of(j + 1);
        }

        static String text(List<String> lines) {
            return String.join("\n", lines) + "\n";
        }
    }

    private static long seed() {
        long seed = Long.getLong("skeptic.mapping.seed", new Random().nextLong());
        // printed so a failure can be replayed with -Dskeptic.mapping.seed=<seed>
        System.out.println("LineMappingPropertyTest seed " + seed);
        return seed;
    }

    private static final int FILES = 12;
    private static final int SIZE = 25;

    @RepeatedTest(4)
    void everyUnchangedLineMapsExactlyAndNoChangedLineMaps() throws IOException, InterruptedException {
        long seed = seed();
        Random random = new Random(seed);
        Map<String, Edit> edits = new TreeMap<>();
        for (int f = 0; f < FILES; f++) {
            edits.put("f" + f + ".txt", Edit.random(random, "f" + f, SIZE));
        }
        Built built = build(edits);
        CommitSha base = built.shas.get("base");
        CommitSha head = built.shas.get("head");

        int mappedCount = 0;
        for (var entry : edits.entrySet()) {
            RepoPath path = RepoPath.of(entry.getKey());
            Edit edit = entry.getValue();
            for (int line = 1; line <= SIZE; line++) {
                Optional<LineRange> actual =
                        built.lines.map(path, LineRange.line(line), base, head).map(LineMapper.MappedRange::lines);
                assertThat(actual)
                        .as("seed %d, %s line %d", seed, path, line)
                        .isEqualTo(edit.expected(line).map(LineRange::line));
                if (actual.isPresent()) {
                    mappedCount++;
                    assertThat(edit.head().get(actual.get().start() - 1))
                            .isEqualTo(edit.base().get(line - 1));
                }
            }
        }
        // the edits leave most lines alone, so a mapper that maps nothing cannot pass
        assertThat(mappedCount).as("seed %d", seed).isGreaterThan(FILES * SIZE / 2);
    }

    @RepeatedTest(4)
    void aRangeMapsOnlyWhenAllItsLinesSurviveTogether() throws IOException, InterruptedException {
        long seed = seed();
        Random random = new Random(seed);
        Map<String, Edit> edits = new TreeMap<>();
        for (int f = 0; f < FILES; f++) {
            edits.put("f" + f + ".txt", Edit.random(random, "f" + f, SIZE));
        }
        Built built = build(edits);
        CommitSha base = built.shas.get("base");
        CommitSha head = built.shas.get("head");

        int present = 0;
        int absent = 0;
        for (var entry : edits.entrySet()) {
            Edit edit = entry.getValue();
            for (int r = 0; r < 10; r++) {
                int start = 1 + random.nextInt(SIZE);
                int end = start + random.nextInt(SIZE - start + 1);
                Optional<Integer> first = edit.expected(start);
                boolean together = first.isPresent();
                for (int line = start; line <= end && together; line++) {
                    together = edit.expected(line).equals(Optional.of(first.get() + line - start));
                }
                Optional<LineRange> expected =
                        together ? Optional.of(LineRange.of(first.get(), first.get() + end - start)) : Optional.empty();
                Optional<LineRange> actual = built.lines
                        .map(RepoPath.of(entry.getKey()), LineRange.of(start, end), base, head)
                        .map(LineMapper.MappedRange::lines);
                assertThat(actual)
                        .as("seed %d, %s lines %d-%d", seed, entry.getKey(), start, end)
                        .isEqualTo(expected);
                if (expected.isPresent()) {
                    present++;
                } else {
                    absent++;
                }
            }
        }
        assertThat(present).as("seed %d: some ranges survive", seed).isPositive();
        assertThat(absent).as("seed %d: some ranges do not", seed).isPositive();
    }

    private Built build(Map<String, Edit> edits) throws IOException, InterruptedException {
        Map<String, String> before = new TreeMap<>();
        Map<String, String> after = new TreeMap<>();
        edits.forEach((path, edit) -> {
            before.put(path, Edit.text(edit.base()));
            after.put(path, Edit.text(edit.head()));
        });
        return build(RepoSpec.builder()
                .commit("base", List.of(), before)
                .commit("head", List.of("base"), after)
                .build());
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
