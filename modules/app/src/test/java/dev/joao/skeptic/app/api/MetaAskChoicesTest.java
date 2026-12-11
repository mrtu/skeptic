package dev.joao.skeptic.app.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.joao.skeptic.app.api.jobs.Api;
import dev.joao.skeptic.app.api.jobs.GateHandlerConfig;
import dev.joao.skeptic.app.config.SkepticProperties;
import dev.joao.skeptic.workflows.ask.AskSettings;
import java.math.BigDecimal;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import tools.jackson.databind.JsonNode;

/**
 * THR-5: {@code Meta} serves a reply's model, effort and budget from {@code skeptic.ask.*}, and a bad value stops the
 * app at start with a message naming the property.
 */
@SpringBootTest(
        properties = {
            GateHandlerConfig.NO_GH,
            "skeptic.review.model=model-b",
            "skeptic.review.allowed-models=model-c",
            "skeptic.ask.model=model-c",
            "skeptic.ask.effort=low",
            "skeptic.ask.budget-usd=1.25",
            "skeptic.ask.max-duration=2m"
        })
@AutoConfigureMockMvc
@ActiveProfiles("test")
class MetaAskChoicesTest {

    @Autowired
    MockMvcTester mvc;

    @Autowired
    SkepticProperties properties;

    @Test
    void metaServesTheConfiguredReplySettings() {
        Api.Response response = new Api(mvc).get("/api/meta", "/api/meta");
        assertThat(response.status()).isEqualTo(200);
        JsonNode meta = response.json();
        assertThat(meta.get("askModel").asString()).isEqualTo("model-c");
        assertThat(meta.get("askEffort").asString()).isEqualTo("low");
        assertThat(meta.get("askBudgetUsd").decimalValue()).isEqualByComparingTo("1.25");
        assertThat(properties.ask().maxDurationOrDefault()).isEqualTo(Duration.ofMinutes(2));
    }

    @Test
    void withNothingConfiguredTheUsersDecisionsAreTheDefaults() {
        SkepticProperties.Ask none = new SkepticProperties.Ask(null, null, null, null);
        SkepticProperties.Review review = new SkepticProperties.Review(
                null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null);
        assertThat(none.model(review)).isEqualTo("claude-opus-5-5");
        assertThat(none.effortOrDefault()).isEqualTo("medium").isEqualTo(AskSettings.DEFAULT_EFFORT);
        assertThat(none.budgetOrDefault())
                .isEqualByComparingTo("2")
                .isEqualByComparingTo(AskSettings.DEFAULT_BUDGET_USD);
        assertThat(none.maxDurationOrDefault()).isEqualTo(AskSettings.DEFAULT_MAX_DURATION);
    }

    @Test
    void aBadValueNamesItsProperty() {
        assertThatThrownBy(() -> new SkepticProperties.Ask(null, "huge", null, null))
                .hasMessageContaining("skeptic.ask.effort");
        assertThatThrownBy(() -> new SkepticProperties.Ask(null, null, BigDecimal.ZERO, null))
                .hasMessageContaining("skeptic.ask.budget-usd");
        assertThatThrownBy(() -> new SkepticProperties.Ask(null, null, null, Duration.ZERO))
                .hasMessageContaining("skeptic.ask.max-duration");
        assertThatThrownBy(() -> new SkepticProperties.Ask(" ", null, null, null))
                .hasMessageContaining("skeptic.ask.model");
        assertThatThrownBy(() -> withAskModel("model-z"))
                .hasMessageContaining("skeptic.ask.model")
                .hasMessageContaining("model-z");
        assertThat(withAskModel("claude-opus-5-5")
                        .ask()
                        .model(withAskModel("claude-opus-5-5").review()))
                .isEqualTo("claude-opus-5-5");
    }

    private static SkepticProperties withAskModel(String model) {
        Path tmp = Path.of(System.getProperty("java.io.tmpdir"));
        return new SkepticProperties(
                tmp,
                tmp.resolve("runs"),
                tmp.resolve("skill"),
                tmp.resolve("corpus"),
                tmp.resolve("netspring"),
                BigDecimal.ONE,
                Map.of(),
                new SkepticProperties.Security("default-src 'self'"),
                new SkepticProperties.Git(null, null),
                new SkepticProperties.Sync(null, null, null),
                SkepticProperties.Mcp.defaults(),
                new SkepticProperties.Review(
                        null, null, null, null, null, null, null, null, null, null, null, null, null, null, List.of(),
                        null),
                new SkepticProperties.Vertex(null, null),
                new SkepticProperties.Ask(model, null, null, null));
    }
}
