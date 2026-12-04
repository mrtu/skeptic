package dev.joao.skeptic.reviewfile;

import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.reviewfile.internal.ReviewFileParserImpl;
import dev.joao.skeptic.reviewfile.internal.ReviewFileViewBuilder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.stream.Stream;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import tools.jackson.databind.ObjectMapper;

/** Tests that the typed view matches the expected golden JSON for each fixture. */
class ReviewFileViewTest {
    private static final boolean UPDATE_GOLDENS = "true".equals(System.getenv("UPDATE_GOLDENS"));
    private static final Path FIXTURES_DIR =
            Paths.get("../../fixtures/review-files").toAbsolutePath().normalize();
    private static final Path GOLDENS_DIR =
            Paths.get("src/test/resources/reviewfile/views").toAbsolutePath().normalize();

    static Stream<String> fixtureNames() throws Exception {
        return Files.list(FIXTURES_DIR)
                .filter(p -> p.getFileName().toString().startsWith("NO-ISSUE_"))
                .filter(p -> p.getFileName().toString().endsWith(".md"))
                .map(p -> p.getFileName().toString().replace(".md", ""))
                .sorted();
    }

    @ParameterizedTest
    @MethodSource("fixtureNames")
    void viewMatchesGolden(String fixtureName) throws Exception {
        Path fixturePath = FIXTURES_DIR.resolve(fixtureName + ".md");
        Path goldenPath = GOLDENS_DIR.resolve(fixtureName + ".json");

        // Parse the review file
        ReviewFileParser parser = new ReviewFileParserImpl();
        ParseResult parseResult = parser.parse(fixturePath);
        assertThat(parseResult.file()).isPresent();

        // Build the typed view
        ReviewFileView view = ReviewFileViewBuilder.build(parseResult.file().get());

        // Serialize to JSON with indentation
        ObjectMapper mapper = new ObjectMapper();
        String actualJson = mapper.writerWithDefaultPrettyPrinter().writeValueAsString(view);

        if (UPDATE_GOLDENS) {
            Files.createDirectories(goldenPath.getParent());
            Files.writeString(goldenPath, actualJson);
            return;
        }

        // Golden must exist
        assertThat(goldenPath).exists();

        String expectedJson = Files.readString(goldenPath);
        assertThat(actualJson).isEqualTo(expectedJson);
    }
}
