package dev.joao.skeptic.app.wiring;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.joao.skeptic.app.api.explain.ExplainProperties;
import dev.joao.skeptic.app.config.SkepticProperties;
import dev.joao.skeptic.workflows.explain.ExplainSettings;
import java.math.BigDecimal;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * {@code skeptic.explain.*} (AI-9): the user's defaults (medium effort, 5 USD, the review's model), what is set when
 * it is, and a bad value stops the app at start.
 */
class ExplainWiringSettingsTest {
    private static SkepticProperties skeptic() {
        return new SkepticProperties(
                Path.of("/data"),
                Path.of("/runs"),
                Path.of("/skill"),
                Path.of("/corpus"),
                Path.of("/netspring"),
                new BigDecimal("30"),
                Map.of(),
                new SkepticProperties.Security("default-src 'self'"));
    }

    @Test
    void theDefaultsAreTheUsersChoices() throws Exception {
        ExplainSettings settings = ExplainWiring.settings(skeptic(), ExplainProperties.none(), 7779);

        assertThat(settings.effort()).isEqualTo("medium");
        assertThat(settings.budgetUsd()).isEqualByComparingTo("5");
        assertThat(settings.model()).isEqualTo(skeptic().review().modelOrDefault());
        assertThat(settings.maxDuration()).isEqualTo(Duration.ofMinutes(15));
        assertThat(settings.mcpUrl()).isEqualTo("http://127.0.0.1:7779/mcp");
        assertThat(settings.expectedMcpTools())
                .contains("mcp__skeptic__submit_explanation")
                .noneMatch(t -> t.contains("thread_reply") || t.contains("submit_finding"));
    }

    @Test
    void whatIsSetIsUsed() throws Exception {
        ExplainSettings settings = ExplainWiring.settings(
                skeptic(), new ExplainProperties(null, "high", new BigDecimal("2.5"), Duration.ofMinutes(3)), 7779);

        assertThat(settings.effort()).isEqualTo("high");
        assertThat(settings.budgetUsd()).isEqualByComparingTo("2.5");
        assertThat(settings.maxDuration()).isEqualTo(Duration.ofMinutes(3));
    }

    @Test
    void aBadValueIsRefused() {
        assertThatThrownBy(() -> new ExplainProperties(null, "huge", null, null))
                .hasMessageContaining("skeptic.explain.effort");
        assertThatThrownBy(() -> new ExplainProperties(null, null, BigDecimal.ZERO, null))
                .hasMessageContaining("skeptic.explain.budget-usd");
        assertThatThrownBy(() -> new ExplainProperties(null, null, null, Duration.ZERO))
                .hasMessageContaining("skeptic.explain.max-duration");
        assertThatThrownBy(() ->
                        ExplainWiring.settings(skeptic(), new ExplainProperties("not-a-model", null, null, null), 7779))
                .hasMessageContaining("skeptic.explain.model");
    }
}
