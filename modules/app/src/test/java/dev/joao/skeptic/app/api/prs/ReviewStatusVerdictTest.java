package dev.joao.skeptic.app.api.prs;

import static dev.joao.skeptic.app.api.prs.ReviewStatusFixtures.fixture;
import static dev.joao.skeptic.app.api.prs.ReviewStatusFixtures.sha;
import static dev.joao.skeptic.app.api.prs.ReviewStatusFixtures.snapshot;
import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.app.api.prs.ReviewHistory.VerdictJson;
import dev.joao.skeptic.app.api.prs.ReviewStatuses.ReviewStatusJson;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/**
 * The verdict of the review file's metadata (P8), mapped to a kind and kept as written: the text is untrusted and
 * passes through as data, whatever it says.
 */
class ReviewStatusVerdictTest {

    @ParameterizedTest
    @CsvSource(
            delimiter = '|',
            quoteCharacter = '"',
            value = {
                "approve.md                     | Approve                                 | APPROVE",
                "request-changes.md             | Request changes                         | REQUEST_CHANGES",
                "request-changes-capitalised.md | Request Changes                         | REQUEST_CHANGES",
                "changes-requested.md           | Changes requested                       | REQUEST_CHANGES",
                "comment.md                     | Comment                                 | COMMENT",
                "other.md                       | Approve with minor fixes                | OTHER",
                "hostile.md                     | <script>alert('x')</script> &amp; Hold | OTHER",
            })
    void theMetadataVerdictOfEachFixtureFile(String file, String text, String kind) {
        ReviewStatuses statuses = new ReviewStatuses(pr -> Optional.of(fixture(file)), Optional::empty);
        ReviewStatusJson status = statuses.status(snapshot(9100, sha('1')), List.of());
        assertThat(status.verdict()).contains(new VerdictJson(text, kind));
        assertThat(status.freshness())
                .as("the fixtures are reviewed at the snapshot's head")
                .isEqualTo("current");
    }

    @Test
    void wordingIsMatchedIgnoringCaseSpaceEmphasisAndAFullStop() {
        assertThat(ReviewHistory.verdict("**Approve.**")).contains(new VerdictJson("**Approve.**", "APPROVE"));
        assertThat(ReviewHistory.verdict("  REQUEST   changes "))
                .contains(new VerdictJson("REQUEST   changes", "REQUEST_CHANGES"));
        assertThat(ReviewHistory.verdict("_Changes Requested_"))
                .hasValueSatisfying(v -> assertThat(v.kind()).isEqualTo("REQUEST_CHANGES"));
        assertThat(ReviewHistory.verdict("comment"))
                .hasValueSatisfying(v -> assertThat(v.kind()).isEqualTo("COMMENT"));
        assertThat(ReviewHistory.verdict("Approved"))
                .hasValueSatisfying(v -> assertThat(v.kind()).isEqualTo("OTHER"));
        assertThat(ReviewHistory.verdict("Request changes please"))
                .hasValueSatisfying(v -> assertThat(v.kind()).isEqualTo("OTHER"));
        assertThat(ReviewHistory.verdict("Needs Discussion")).contains(new VerdictJson("Needs Discussion", "OTHER"));
        assertThat(ReviewHistory.verdict("  ")).isEmpty();
        assertThat(ReviewHistory.verdict("**.**")).isEmpty();
    }

    @Test
    void longTextIsCutToTheContractsLimitWithoutSplittingACharacter() {
        String text = "x".repeat(ReviewHistory.MAX_TEXT - 1) + "😀" + "tail";
        VerdictJson verdict = ReviewHistory.verdict(text).orElseThrow();
        // The contract's maxLength counts code points, so the emoji is the 2,000th character and stays
        assertThat(verdict.text()).isEqualTo("x".repeat(ReviewHistory.MAX_TEXT - 1) + "😀");
        assertThat(verdict.kind()).isEqualTo("OTHER");
        String plain = "y".repeat(ReviewHistory.MAX_TEXT + 5);
        assertThat(ReviewHistory.verdict(plain).orElseThrow().text()).hasSize(ReviewHistory.MAX_TEXT);
        assertThat(ReviewHistory.cut("z".repeat(ReviewHistory.MAX_TEXT))).hasSize(ReviewHistory.MAX_TEXT);
    }

    @Test
    void aFileWithNoMetadataVerdictHasNone() {
        ReviewStatuses statuses = new ReviewStatuses(
                pr -> Optional.of(ReviewStatusFixtures.reviewFile(9109, sha('1'), " ")), Optional::empty);
        assertThat(statuses.status(snapshot(9109, sha('1')), List.of()).verdict())
                .isEmpty();
    }
}
