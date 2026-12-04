package dev.joao.skeptic.reviewfile;

import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.core.model.Disposition;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.jupiter.api.Test;

/** Malformed content becomes a problem and stays in the file, so the round trip still holds. */
class ReviewFileProblemsTest {

    private static final String HEAD = """
            # PR #104 Review - Test

            | Review metadata | |
            |---|---|
            | PR | #104 |
            | Reviewed at head | 0123456789abcdef0123456789abcdef01234567 |
            | Verdict | Hold |

            ## Findings
            """;

    private static final String LOG = """
            ## Review log
            ### 2026-01-16 - re-review @ `abc1234` (skill 2026-09-09) - Hold

            | ID | Disposition | Rationale |
            |---|---|---|
            %s
            """;

    @Test
    void unknownSeverityLetterIsAProblem() {
        String text = HEAD + "##### 104-Z1 - Odd letter\n- **Raised:** 2026-01-10\n";
        assertThat(messages(text)).anyMatch(m -> m.contains("104-Z1"));
        assertRoundTrips(text);
    }

    @Test
    void malformedDispositionIdIsAProblem() {
        String text = HEAD + LOG.formatted("| W1 | Open | no PR prefix |");
        assertThat(view(text).problems()).extracting(ParseProblem::message).contains("Malformed finding ID: W1");
        assertRoundTrips(text);
    }

    @Test
    void unknownDispositionIsAProblem() {
        String text = HEAD + LOG.formatted("| 104-W1 | Accepted | not a skill label |");
        assertThat(view(text).problems()).extracting(ParseProblem::message).contains("Unknown disposition: Accepted");
        assertRoundTrips(text);
    }

    @Test
    void decoratedLabelsAreNormalised() {
        String rows = String.join(
                "\n",
                "| 104-W1 | **Fixed** | bold |",
                "| 104-W2 | Open * | footnote |",
                "| 104-W3 | Open (reduced) | note |");
        ReviewFileView view = view(HEAD + LOG.formatted(rows));
        assertThat(view.problems()).isEmpty();
        assertThat(view.logEntries().getFirst().dispositions())
                .extracting(DispositionRow::disposition)
                .containsExactly(Disposition.FIXED, Disposition.OPEN, Disposition.OPEN);
    }

    @Test
    void separatorRowsAreNotProblems() {
        assertThat(view(HEAD + LOG.formatted("| 104-W1 | Open | fine |")).problems())
                .isEmpty();
    }

    private static ReviewFileView view(String text) {
        return ReviewFileParser.create()
                .parse(text.getBytes(StandardCharsets.UTF_8))
                .file()
                .orElseThrow()
                .buildView();
    }

    private static List<String> messages(String text) {
        ParseResult result = ReviewFileParser.create().parse(text.getBytes(StandardCharsets.UTF_8));
        var all = new java.util.ArrayList<>(result.problems());
        result.file().ifPresent(f -> all.addAll(f.buildView().problems()));
        return all.stream().map(ParseProblem::message).toList();
    }

    private static void assertRoundTrips(String text) {
        byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
        ReviewFile file = ReviewFileParser.create().parse(bytes).file().orElseThrow();
        assertThat(new String(ReviewFileWriter.create().write(file), StandardCharsets.UTF_8))
                .isEqualTo(text);
    }
}
