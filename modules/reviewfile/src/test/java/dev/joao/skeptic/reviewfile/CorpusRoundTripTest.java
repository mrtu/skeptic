package dev.joao.skeptic.reviewfile;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.*;
import java.util.stream.Stream;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Corpus test that round-trips all real review files from the user's pr-analysis directory. Tagged
 * with {@code corpus} so it only runs when explicitly requested.
 */
@Tag("corpus")
class CorpusRoundTripTest {

    private static final String CORPUS_DIR_ENV = "SKEPTIC_CORPUS_DIR";
    private static final Path DEFAULT_CORPUS_DIR = Paths.get(System.getProperty("user.home"))
            .resolve("IdeaProjects/netspring-extra/_investigations/pr-analysis");

    @Test
    void roundTripAllCorpusFiles() throws IOException {
        Path corpusDir = getCorpusDir();

        if (!Files.exists(corpusDir)) {
            System.err.println(
                    "Corpus directory not found: " + corpusDir + ". Set " + CORPUS_DIR_ENV + " to override.");
            return;
        }

        try (Stream<Path> files = Files.list(corpusDir)) {
            List<Path> reviewFiles = files.filter(p -> p.toString().endsWith("_review.md")
                            || p.toString().endsWith("_rereview.md")
                            || p.toString().endsWith("_rebase.md"))
                    .toList();

            if (reviewFiles.isEmpty()) {
                fail("No review files found in " + corpusDir);
            }

            System.out.println("Found " + reviewFiles.size() + " review files in " + corpusDir);

            ReviewFileParser parser = ReviewFileParser.create();
            ReviewFileWriter writer = ReviewFileWriter.create();

            int successCount = 0;
            int failureCount = 0;
            List<String> failures = new ArrayList<>();
            Map<String, Integer> failureReasons = new HashMap<>();

            int totalFindings = 0;
            int totalLogEntries = 0;
            int filesWithViews = 0;
            int viewFailures = 0;
            Map<String, Integer> problemKinds = new TreeMap<>();

            for (Path file : reviewFiles) {
                try {
                    byte[] originalBytes = Files.readAllBytes(file);
                    ParseResult result = parser.parse(originalBytes);

                    if (result.file().isEmpty()) {
                        failureCount++;
                        String reason = "parse failed";
                        failures.add(file.getFileName() + ": " + reason + " with "
                                + result.problems().size() + " problems");
                        failureReasons.merge(reason, 1, Integer::sum);
                        continue;
                    }

                    ReviewFile reviewFile = result.file().get();
                    byte[] writtenBytes = writer.write(reviewFile);

                    if (!java.util.Arrays.equals(originalBytes, writtenBytes)) {
                        failureCount++;
                        String reason = "round-trip not byte-identical";
                        failures.add(file.getFileName() + ": " + reason + " (original=" + originalBytes.length
                                + " bytes, written=" + writtenBytes.length + " bytes)");
                        failureReasons.merge(reason, 1, Integer::sum);
                    } else {
                        successCount++;
                    }

                    // Try to build typed view
                    try {
                        ReviewFileView view = reviewFile.buildView();
                        filesWithViews++;
                        totalFindings += view.findings().size();
                        totalLogEntries += view.logEntries().size();
                        // Group by message prefix only, so no corpus text reaches the output
                        view.problems().forEach(p -> problemKinds.merge(kindOf(p.message()), 1, Integer::sum));
                    } catch (Exception e) {
                        viewFailures++;
                        String reason = "view build failed: " + e.getClass().getSimpleName();
                        failureReasons.merge(reason, 1, Integer::sum);
                    }
                } catch (Exception e) {
                    failureCount++;
                    failures.add(file.getFileName() + ": exception during round-trip: " + e.getMessage());
                }
            }

            System.out.println("\n=== Corpus Round-Trip Results ===");
            System.out.println("Files processed: " + reviewFiles.size());
            System.out.println(
                    "Round-trip success: " + successCount + " (" + (100 * successCount / reviewFiles.size()) + "%)");
            System.out.println("Round-trip failures: " + failureCount);

            System.out.println("\n=== Typed View Results ===");
            System.out.println("Files with views: " + filesWithViews);
            System.out.println("View build failures: " + viewFailures);
            System.out.println("Total findings parsed: " + totalFindings);
            System.out.println("Total log entries parsed: " + totalLogEntries);
            System.out.println("View problems by kind: " + problemKinds);

            if (!failureReasons.isEmpty()) {
                System.out.println("\n=== Top Failure Reasons ===");
                failureReasons.entrySet().stream()
                        .sorted((a, b) -> Integer.compare(b.getValue(), a.getValue()))
                        .limit(5)
                        .forEach(e -> System.out.println("  " + e.getValue() + "x - " + e.getKey()));
            }

            if (!failures.isEmpty() && failures.size() <= 10) {
                System.out.println("\n=== Failures ===");
                for (String failure : failures) {
                    System.out.println("  - " + failure);
                }
            } else if (!failures.isEmpty()) {
                System.out.println("\n=== First 10 Failures (of " + failures.size() + ") ===");
                failures.stream().limit(10).forEach(f -> System.out.println("  - " + f));
            }

            assertEquals(reviewFiles.size(), successCount, "All corpus files should round-trip byte-identically");
        }
    }

    private static String kindOf(String message) {
        int colon = message.indexOf(':');
        return colon < 0 ? message : message.substring(0, colon);
    }

    private Path getCorpusDir() {
        String envDir = System.getenv(CORPUS_DIR_ENV);
        return envDir != null ? Paths.get(envDir) : DEFAULT_CORPUS_DIR;
    }
}
