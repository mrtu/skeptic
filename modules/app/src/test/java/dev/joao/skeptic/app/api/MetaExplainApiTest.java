package dev.joao.skeptic.app.api;

import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.app.api.jobs.Api;
import dev.joao.skeptic.app.api.jobs.GateHandlerConfig;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import tools.jackson.databind.JsonNode;

/**
 * {@code Meta.explainModel}, {@code explainEffort} and {@code explainBudgetUsd} (AI-9): {@code skeptic.explain.*} as
 * set, the model the review's when it is not.
 */
@SpringBootTest(properties = {GateHandlerConfig.NO_GH, "skeptic.explain.effort=high", "skeptic.explain.budget-usd=4.5"})
@AutoConfigureMockMvc
@ActiveProfiles("test")
class MetaExplainApiTest {

    @Autowired
    MockMvcTester mvc;

    @Test
    void metaServesTheExplanationsSettings() {
        Api.Response response = new Api(mvc).get("/api/meta", "/api/meta");

        JsonNode meta = response.json();
        assertThat(meta.get("explainEffort").asString()).isEqualTo("high");
        assertThat(meta.get("explainBudgetUsd").decimalValue()).isEqualByComparingTo("4.5");
        assertThat(meta.get("explainModel").asString())
                .isEqualTo(meta.get("reviewModels").get(0).asString());
    }
}
