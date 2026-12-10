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
 * {@code Meta.githubUrl} (UX §6, P10): the base every GitHub link is built from comes from {@code
 * skeptic.git.github-url}, never from PR data, and never carries what a fetch URL may hold beyond the repository's
 * address.
 */
@SpringBootTest(
        properties = {
            GateHandlerConfig.NO_GH,
            "skeptic.git.github-url=https://someone:secret-token@GitHub.example.com:8443/org/repo.git/?x=1#frag"
        })
@AutoConfigureMockMvc
@ActiveProfiles("test")
class MetaApiTest {

    @Autowired
    MockMvcTester mvc;

    @Test
    void metaServesTheConfiguredRepositoryAddressWithoutCredentials() {
        Api.Response response = new Api(mvc).get("/api/meta", "/api/meta");
        assertThat(response.status()).isEqualTo(200);
        JsonNode meta = response.json();
        assertThat(meta.get("githubUrl").asString()).isEqualTo("https://github.example.com:8443/org/repo");
        assertThat(response.body()).doesNotContain("secret-token").doesNotContain("someone");
    }

    @Test
    void theDefaultIsTheNetspringRepository() {
        assertThat(MetaController.githubUrl("https://github.com/netspringio/netspring"))
                .contains("https://github.com/netspringio/netspring");
    }

    @Test
    void onlyAnHttpsAddressIsServed() {
        assertThat(MetaController.githubUrl("https://github.com/org/repo/")).contains("https://github.com/org/repo");
        assertThat(MetaController.githubUrl("https://github.com/org/repo.git")).contains("https://github.com/org/repo");
        assertThat(MetaController.githubUrl("HTTPS://github.com/org/repo")).contains("https://github.com/org/repo");
        assertThat(MetaController.githubUrl("http://github.com/org/repo")).isEmpty();
        assertThat(MetaController.githubUrl("javascript:alert(1)")).isEmpty();
        assertThat(MetaController.githubUrl("git@github.com:org/repo.git")).isEmpty();
        assertThat(MetaController.githubUrl("https:///org/repo")).isEmpty();
        assertThat(MetaController.githubUrl("https://github.com/a b")).isEmpty();
    }
}
