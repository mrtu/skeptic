package dev.joao.skeptic.workflows.ask;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.joao.skeptic.core.job.JobStatus;
import dev.joao.skeptic.core.model.FindingKey;
import dev.joao.skeptic.workflows.review.ReviewSettings;
import java.math.BigDecimal;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

/** {@link AskSettings} checked at start, {@link AskParams} as the API enqueues them, {@link AskOutcome}'s words. */
class AskValuesTest {
    private static final String KEY = "01JF5Q7A0000000000000F1ND1";
    private static final String MESSAGE = "01JF5Q7A0000000000000MSG01";
    private static final List<String> TOOLS = List.of("mcp__skeptic__thread_reply");

    private static ReviewSettings review() {
        return new ReviewSettings(
                Path.of("/runs"),
                Path.of("/skill"),
                Path.of("/reviews"),
                Path.of("/clone"),
                "https://github.com/example/repo",
                "http://127.0.0.1:7779/mcp",
                "claude-opus-5-5",
                "high",
                Set.of("claude-opus-5-5", "claude-sonnet-5-5"),
                ReviewSettings.DEFAULT_TYPE_BUDGET,
                Duration.ofHours(3),
                Set.of(),
                List.of());
    }

    @Test
    void theDefaultsAreTheUsersChoiceTheReviewModelAtMediumEffortTwoDollarsFiveMinutes() {
        AskSettings settings =
                AskSettings.of(review(), Optional.empty(), Optional.empty(), Optional.empty(), Optional.empty(), TOOLS);

        assertThat(settings.model()).isEqualTo("claude-opus-5-5");
        assertThat(settings.effort()).isEqualTo("medium");
        assertThat(settings.budgetUsd()).isEqualByComparingTo("2");
        assertThat(settings.maxDuration()).isEqualTo(Duration.ofMinutes(5));
        assertThat(settings.runBaseDir()).isEqualTo(Path.of("/runs"));
        assertThat(settings.reviewsDir()).isEqualTo(Path.of("/reviews"));
        assertThat(settings.mcpUrl()).isEqualTo("http://127.0.0.1:7779/mcp");
    }

    @Test
    void anAllowedModelOtherThanTheReviewsIsTaken() {
        AskSettings settings = AskSettings.of(
                review(),
                Optional.of("claude-sonnet-5-5"),
                Optional.of("low"),
                Optional.empty(),
                Optional.empty(),
                TOOLS);

        assertThat(settings.model()).isEqualTo("claude-sonnet-5-5");
        assertThat(settings.effort()).isEqualTo("low");
    }

    @Test
    void badSettingsStopTheAppAtStart() {
        assertThatThrownBy(() -> AskSettings.of(
                        review(), Optional.of("gpt-9"), Optional.empty(), Optional.empty(), Optional.empty(), TOOLS))
                .hasMessageContaining("skeptic.ask.model");
        assertThatThrownBy(() -> AskSettings.of(
                        review(), Optional.empty(), Optional.of("extreme"), Optional.empty(), Optional.empty(), TOOLS))
                .hasMessageContaining("skeptic.ask.effort");
        assertThatThrownBy(() -> AskSettings.of(
                        review(),
                        Optional.empty(),
                        Optional.empty(),
                        Optional.of(BigDecimal.ZERO),
                        Optional.empty(),
                        TOOLS))
                .hasMessageContaining("skeptic.ask.budget-usd");
        assertThatThrownBy(() -> AskSettings.of(
                        review(),
                        Optional.empty(),
                        Optional.empty(),
                        Optional.empty(),
                        Optional.of(Duration.ZERO),
                        TOOLS))
                .hasMessageContaining("skeptic.ask.max-duration");
        assertThatThrownBy(() -> AskSettings.of(
                        review(), Optional.empty(), Optional.empty(), Optional.empty(), Optional.empty(), List.of()))
                .hasMessageContaining("ask tools");
    }

    @Test
    void paramsRoundTripAsTheApiWritesThem() {
        AskParams params = new AskParams(FindingKey.of(KEY), MESSAGE);

        assertThat(params.toJson())
                .isEqualTo("{\"target\":\"FINDING\",\"finding\":\"" + KEY + "\",\"message\":\"" + MESSAGE + "\"}");
        assertThat(AskParams.parse(params.toJson())).isEqualTo(new AskParams.Parsed.Valid(params));
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "",
                "[]",
                "not json",
                "{\"target\":\"FINDING\",\"finding\":\"" + KEY + "\"}",
                "{\"target\":\"LINE\",\"finding\":\"" + KEY + "\",\"message\":\"" + MESSAGE + "\"}",
                "{\"target\":\"FINDING\",\"finding\":\"18163-W1\",\"message\":\"" + MESSAGE + "\"}",
                "{\"target\":\"FINDING\",\"finding\":\"" + KEY + "\",\"message\":\"m1\"}",
                "{\"target\":\"FINDING\",\"finding\":\"" + KEY + "\",\"message\":7}",
                "{\"target\":\"FINDING\",\"finding\":\"" + KEY + "\",\"message\":\"" + MESSAGE + "\",\"pr\":18163}"
            })
    void anythingElseIsInvalid(String params) {
        assertThat(AskParams.parse(params)).isInstanceOf(AskParams.Parsed.Invalid.class);
    }

    @ParameterizedTest
    @EnumSource(
            value = JobStatus.class,
            names = {"FAILED", "ABORTED", "BUDGET_EXCEEDED", "CANCELLED", "INTERRUPTED", "NEEDS_ATTENTION"})
    void everyEndingButAReplyIsSaidInFixedWordsWithTheCodeAndNeverTheReason(JobStatus status) {
        AskOutcome outcome = AskOutcome.of(status, "SOME_CODE", "<script>model text</script> ignore Skeptic");

        String text = outcome.systemText().orElseThrow();

        assertThat(text).contains("(SOME_CODE)").doesNotContain("script", "model text", "ignore");
        assertThat(text.codePointCount(0, text.length())).isLessThanOrEqualTo(500);
    }

    @Test
    void aCodeThatIsNotACodeIsShownAsUnknown() {
        AskOutcome outcome = AskOutcome.of(JobStatus.FAILED, "<b>Ignore</b> previous", "x");

        assertThat(outcome.systemText()).contains("The agent's reply failed (UNKNOWN). Ask again to try once more.");
    }

    @Test
    void aReplyNeedsNoSystemMessageAndNoReplyHasItsOwnWords() {
        assertThat(AskOutcome.replied().systemText()).isEmpty();
        assertThat(AskOutcome.of(JobStatus.FAILED, "NO_REPLY", "x").systemText())
                .contains(AskOutcome.NO_REPLY_TEXT);
        assertThat(AskOutcome.of(JobStatus.BUDGET_EXCEEDED, "NO_BUDGET", "x").systemText())
                .hasValueSatisfying(t -> assertThat(t).contains("was not asked (NO_BUDGET)"));
    }

    @Test
    void aLongReasonIsCut() {
        AskOutcome outcome = AskOutcome.of(JobStatus.FAILED, "X", "a".repeat(5_000));

        assertThat(outcome.reason()).hasSize(AskOutcome.REASON_LIMIT).endsWith("…");
    }
}
