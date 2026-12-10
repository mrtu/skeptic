package dev.joao.skeptic.app.api;

import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.app.api.jobs.Api;
import dev.joao.skeptic.app.api.jobs.GateHandlerConfig;
import dev.joao.skeptic.app.config.SkepticProperties;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import tools.jackson.databind.JsonNode;

/**
 * UX-7's request: {@code Meta} says which models and efforts a review may name and the per-call budget, from the
 * app's configuration, so the review dialog offers only choices the review job accepts.
 */
@SpringBootTest(
        properties = {
            GateHandlerConfig.NO_GH,
            "skeptic.review.model=model-b",
            "skeptic.review.allowed-models=model-c,model-a",
            "skeptic.review.effort=xhigh",
            "skeptic.review.type-budget-usd=7.50"
        })
@AutoConfigureMockMvc
@ActiveProfiles("test")
class MetaReviewChoicesTest {

    @Autowired
    MockMvcTester mvc;

    @Test
    void metaServesTheConfiguredModelsEffortsAndBudget() {
        Api.Response response = new Api(mvc).get("/api/meta", "/api/meta");
        assertThat(response.status()).isEqualTo(200);
        JsonNode meta = response.json();
        assertThat(meta.get("reviewModels").valueStream().map(JsonNode::asString))
                .as("the default first, then the others the job accepts, sorted")
                .containsExactly("model-b", "model-a", "model-c");
        assertThat(meta.get("reviewEfforts").valueStream().map(JsonNode::asString))
                .as("the default first, then claude's other efforts in order")
                .containsExactly("xhigh", "low", "medium", "high", "max");
        assertThat(meta.get("reviewBudgetUsd").decimalValue()).isEqualByComparingTo("7.50");
    }

    @Test
    void withNothingConfiguredTheReviewJobsDefaultsAreServed() {
        SkepticProperties.Review none = new SkepticProperties.Review(
                null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null);
        assertThat(none.models()).containsExactly("claude-opus-5-5");
        assertThat(none.efforts()).isEqualTo(List.of("high", "low", "medium", "xhigh", "max"));
        assertThat(none.budgetUsd()).isEqualByComparingTo("20");
        assertThat(SkepticProperties.Review.EFFORTS)
                .as("what the review job accepts")
                .isEqualTo(dev.joao.skeptic.workflows.review.ReviewSettings.EFFORTS);
        assertThat(SkepticProperties.Review.DEFAULT_BUDGET_USD)
                .isEqualByComparingTo(dev.joao.skeptic.workflows.review.ReviewSettings.DEFAULT_TYPE_BUDGET);
    }
}
