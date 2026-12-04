package dev.joao.skeptic.reviewfile;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

/** Tests that review files can be parsed and written back byte-identically. */
class ReviewFileRoundTripTest {

    private static final Path FIXTURES_DIR = Paths.get("../../fixtures/review-files");

    static Stream<Path> fixtureFiles() throws IOException {
        Path fixturesPath = FIXTURES_DIR.toAbsolutePath().normalize();
        if (!Files.exists(fixturesPath)) {
            // Try project root relative path
            fixturesPath = Paths.get("fixtures/review-files").toAbsolutePath().normalize();
        }
        if (!Files.exists(fixturesPath)) {
            return Stream.empty();
        }
        return Files.list(fixturesPath)
                .filter(p -> p.toString().endsWith(".md"))
                .filter(p -> !p.getFileName().toString().startsWith("FAIL_"));
    }

    @ParameterizedTest
    @MethodSource("fixtureFiles")
    void roundTripIsIdentical(Path fixturePath) throws IOException {
        byte[] originalBytes = Files.readAllBytes(fixturePath);

        ReviewFileParser parser = ReviewFileParser.create();
        ParseResult result = parser.parse(originalBytes);

        assertTrue(result.file().isPresent(), "Parse should succeed for " + fixturePath);
        if (!result.problems().isEmpty()) {
            System.out.println("Warnings for " + fixturePath + ": " + result.problems());
        }

        ReviewFileWriter writer = ReviewFileWriter.create();
        byte[] writtenBytes = writer.write(result.file().get());

        String original = new String(originalBytes);
        String written = new String(writtenBytes);

        assertEquals(original, written, "Round-trip should be byte-identical for " + fixturePath.getFileName());
    }

    @Test
    void parseSimpleReview() {
        String content = """
                # PR #101 Review - Test

                | Review metadata | |
                |---|---|
                | PR | #101 |
                | Verdict | Approve |

                ## Summary
                Test summary.

                ## Verdict
                Approve.
                """;

        ReviewFileParser parser = ReviewFileParser.create();
        ParseResult result = parser.parse(content.getBytes());

        assertTrue(result.isSuccess(), "Parse should succeed");
        ReviewFile file = result.file().orElseThrow();

        // Check we have blocks
        assertFalse(file.blocks().isEmpty());

        // Write back and compare
        ReviewFileWriter writer = ReviewFileWriter.create();
        byte[] written = writer.write(file);

        String writtenString = new String(written);

        assertEquals(content, writtenString, "Round-trip should preserve content");
    }

    private String repr(String s) {
        return s.replace("\n", "\\n").replace("\r", "\\r");
    }
}
