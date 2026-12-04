package dev.joao.skeptic.analyse.facts;

import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.analyse.internal.facts.*;
import dev.joao.skeptic.core.facts.*;
import dev.joao.skeptic.core.finding.ReviewScope;
import dev.joao.skeptic.core.git.*;
import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.pr.*;
import dev.joao.skeptic.core.testing.*;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.Instant;
import java.util.*;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.SerializationFeature;

/**
 * Golden test for PR 101 from fixtures. Generates facts.json and summary.md. Set system property
 * UPDATE_GOLDENS=true to regenerate golden files.
 */
class GoldenFactsTest {
    private static final boolean UPDATE_GOLDENS = "true".equals(System.getenv("UPDATE_GOLDENS"));
    private static final Path RESOURCES = Paths.get("src/test/resources/facts");

    @Test
    void pr101GoldenFactsAndSummary() throws Exception {
        // Build context from fixtures
        CommitSha head = new CommitSha("96c6d8484715281fdbe6dd51828350e4a113ae41");
        CommitSha base = new CommitSha("b04ea6a28ba89f2fe0147a74bcb191cce921827b");

        InMemoryGit git = buildFixtureRepo();
        PrDiff diff = buildPr101Diff(git, base, head);
        PrSnapshot snapshot = buildPr101Snapshot(head, base);
        FactContext context = new FactContext(
                new ReviewScope(JobId.of("01ARZ3NDEKTSV4RRFFQ69G5FAV"), new PrNumber(101), base, head, Set.of()),
                snapshot,
                diff);

        // Build facts with all tier 1 providers
        MutableClock clock = new MutableClock(Instant.parse("2026-12-04T10:00:00Z"));
        InMemoryFindings findings =
                new InMemoryFindings(git, (b, h) -> diff, new dev.joao.skeptic.core.id.UlidGenerator(clock));

        List<FactProvider> providers = List.of(
                new SizeFactProvider(),
                new FileClassFactProvider(),
                new CiCheckFactProvider(),
                new ThreadsFactProvider(),
                new StackFactProvider(),
                new DependencyChangeFactProvider(),
                new MigrationFactProvider(),
                new ConfigKeyFactProvider(),
                new SchemaChangeFactProvider(),
                new TextSignalFactProvider(),
                new PriorFindingsFactProvider(findings));

        FactsBuilder builder = new FactsBuilder(providers, clock);
        FactsPack pack = builder.build(context);

        // Serialize to JSON
        ObjectMapper mapper = new ObjectMapper();
        mapper.writer(SerializationFeature.INDENT_OUTPUT);
        String factsJson = mapper.writerWithDefaultPrettyPrinter().writeValueAsString(pack);

        // Render summary
        FactsSummaryRenderer renderer = new FactsSummaryRenderer();
        String summary = renderer.render(pack);

        Path factsPath = RESOURCES.resolve("pr101-facts.json");
        Path summaryPath = RESOURCES.resolve("pr101-summary.md");

        if (UPDATE_GOLDENS) {
            Files.createDirectories(RESOURCES);
            Files.writeString(factsPath, factsJson);
            Files.writeString(summaryPath, summary);
        }

        // Missing goldens fail the test, so a fresh checkout can never pass by regenerating them
        assertThat(factsPath).exists();
        assertThat(summaryPath).exists();
        assertThat(factsJson).isEqualTo(Files.readString(factsPath));
        assertThat(summary).isEqualTo(Files.readString(summaryPath));
        assertThat(pack.pr().value()).isEqualTo(101);
        assertThat(pack.head()).isEqualTo(head);
        assertThat(pack.mergeBase()).isEqualTo(base);
    }

    private InMemoryGit buildFixtureRepo() {
        // Simplified fixture based on make-repo.sh
        RepoSpec spec = RepoSpec.builder()
                .commit(
                        "master.1",
                        List.of(),
                        Map.of(
                                "src/main/java/io/example/core/Calculator.java",
                                "package io.example.core;\n\npublic class Calculator {\n    public int add(int a, int b) {\n        return a + b;\n    }\n}\n",
                                ".gitignore",
                                "*.class\ntarget/\n"))
                .commit(
                        "master.4",
                        List.of("master.1"),
                        Map.of(
                                "src/main/java/io/example/core/Calculator.java",
                                "package io.example.core;\n\npublic class Calculator {\n    public int add(int a, int b) {\n        return a + b;\n    }\n    public int multiply(int a, int b) {\n        return a * b;\n    }\n}\n",
                                ".gitignore",
                                "*.class\ntarget/\n"))
                .commit(
                        "pr101.head",
                        List.of("master.4"),
                        Map.of(
                                "src/main/java/io/example/core/Calculator.java",
                                "package io.example.core;\n\npublic class Calculator {\n    public int add(int a, int b) {\n        return a + b;\n    }\n    public int subtract(int a, int b) {\n        return a - b;\n    }\n    public int multiply(int a, int b) {\n        return a * b;\n    }\n}\n",
                                "src/main/java/io/example/model/User.java",
                                "package io.example.model;\n\npublic class User {\n    private String name;\n}\n",
                                "src/test/java/io/example/core/CalculatorTest.java",
                                "package io.example.core;\n\nimport org.junit.jupiter.api.Test;\n\nclass CalculatorTest {\n    @Test\n    void testSubtract() {\n        // TODO implement\n    }\n}\n",
                                "build.sh",
                                "#!/bin/bash\necho 'Building...'\n",
                                ".gitignore",
                                "*.class\ntarget/\n"),
                        Map.of("build.sh", "100755"))
                .ref("refs/heads/master", "master.4")
                .ref("refs/pull/101/head", "pr101.head")
                .build();

        return InMemoryGit.of(spec);
    }

    private PrDiff buildPr101Diff(InMemoryGit git, CommitSha base, CommitSha head) {
        // Simplified diff - in reality would use DiffSource
        List<FileDiff> files = List.of(
                new FileDiff(
                        ChangeType.MODIFIED,
                        Optional.of(new RepoPath("src/main/java/io/example/core/Calculator.java")),
                        Optional.of(new RepoPath("src/main/java/io/example/core/Calculator.java")),
                        Optional.of("100644"),
                        Optional.of("100644"),
                        0,
                        false,
                        List.of(new Hunk(
                                1,
                                6,
                                1,
                                9,
                                List.of(
                                        DiffLine.context(1, 1, "package io.example.core;"),
                                        DiffLine.context(2, 2, ""),
                                        DiffLine.context(3, 3, "public class Calculator {"),
                                        DiffLine.context(4, 4, "    public int add(int a, int b) {"),
                                        DiffLine.context(5, 5, "        return a + b;"),
                                        DiffLine.context(6, 6, "    }"),
                                        DiffLine.added(7, "    public int subtract(int a, int b) {"),
                                        DiffLine.added(8, "        return a - b;"),
                                        DiffLine.added(9, "    }"))))),
                new FileDiff(
                        ChangeType.ADDED,
                        Optional.empty(),
                        Optional.of(new RepoPath("src/main/java/io/example/model/User.java")),
                        Optional.empty(),
                        Optional.of("100644"),
                        0,
                        false,
                        List.of(new Hunk(
                                0,
                                0,
                                1,
                                4,
                                List.of(
                                        DiffLine.added(1, "package io.example.model;"),
                                        DiffLine.added(2, ""),
                                        DiffLine.added(3, "public class User {"),
                                        DiffLine.added(4, "    private String name;"),
                                        DiffLine.added(5, "}"))))),
                new FileDiff(
                        ChangeType.ADDED,
                        Optional.empty(),
                        Optional.of(new RepoPath("src/test/java/io/example/core/CalculatorTest.java")),
                        Optional.empty(),
                        Optional.of("100644"),
                        0,
                        false,
                        List.of(new Hunk(
                                0,
                                0,
                                1,
                                10,
                                List.of(
                                        DiffLine.added(1, "package io.example.core;"),
                                        DiffLine.added(2, ""),
                                        DiffLine.added(3, "import org.junit.jupiter.api.Test;"),
                                        DiffLine.added(4, ""),
                                        DiffLine.added(5, "class CalculatorTest {"),
                                        DiffLine.added(6, "    @Test"),
                                        DiffLine.added(7, "    void testSubtract() {"),
                                        DiffLine.added(8, "        // TODO implement"),
                                        DiffLine.added(9, "    }"),
                                        DiffLine.added(10, "}"))))),
                new FileDiff(
                        ChangeType.ADDED,
                        Optional.empty(),
                        Optional.of(new RepoPath("build.sh")),
                        Optional.empty(),
                        Optional.of("100755"),
                        0,
                        false,
                        List.of()));

        return new PrDiff(base, head, files);
    }

    private PrSnapshot buildPr101Snapshot(CommitSha head, CommitSha base) {
        PrContext context = new PrContext(
                new PrNumber(101),
                "Add subtract method and User model",
                "test-author",
                "",
                "OPEN",
                "master",
                base,
                List.of(),
                List.of(),
                List.of(
                        new CiCheck("CI", "SUCCESS", List.of(), List.of()),
                        new CiCheck("Tests", "SUCCESS", List.of(), List.of())),
                List.of());

        return new PrSnapshot(
                new PrNumber(101),
                "Add subtract method and User model",
                "test-author",
                "https://github.com/example/repo/pull/101",
                "master",
                head,
                base,
                base,
                Instant.parse("2026-01-09T11:00:00Z"),
                context);
    }
}
