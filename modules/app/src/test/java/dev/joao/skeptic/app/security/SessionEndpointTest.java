package dev.joao.skeptic.app.security;

import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.app.api.jobs.OpenApiContract;
import java.time.Instant;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpStatus;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * {@code POST /api/session} (review of wave 2c, C4): the one state-changing request that needs no token, and only
 * from this machine.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class SessionEndpointTest {

    @Autowired
    MockMvcTester mvc;

    @Test
    void aLocalClientGetsTheSessionTokenWithoutHavingOne() throws Exception {
        MvcTestResult result =
                mvc.post().uri("/api/session").header("Host", "127.0.0.1:7779").exchange();

        assertThat(result).hasStatusOk();
        assertThat(result.getResponse().getHeader("Cache-Control")).isEqualTo("no-store");
        String body = result.getResponse().getContentAsString();
        OpenApiContract.get()
                .assertValid("POST", "/api/session", 200, result.getResponse().getContentType(), body);
        JsonNode json = JsonMapper.builder().build().readTree(body);
        assertThat(json.get("token").asString()).isEqualTo(SessionTokenFilter.getSessionToken());
        assertThat(Instant.parse(json.get("expiresAt").asString())).isAfter(Instant.parse("2000-01-01T00:00:00Z"));

        // And the token it hands out is accepted
        assertThat(mvc.post()
                        .uri("/api/meta")
                        .header("Host", "127.0.0.1:7779")
                        .header(SessionTokenFilter.HEADER, json.get("token").asString()))
                .hasStatus(HttpStatus.METHOD_NOT_ALLOWED);
    }

    @Test
    void crossSitePagesAndOtherMachinesGetNoToken() {
        assertThat(mvc.post()
                        .uri("/api/session")
                        .header("Host", "127.0.0.1:7779")
                        .header("Origin", "https://evil.example"))
                .hasStatus(HttpStatus.FORBIDDEN);
        assertThat(mvc.post()
                        .uri("/api/session")
                        .header("Host", "127.0.0.1:7779")
                        .header("Sec-Fetch-Site", "cross-site"))
                .hasStatus(HttpStatus.FORBIDDEN);
        assertThat(mvc.post().uri("/api/session").header("Host", "evil.example:7779"))
                .hasStatus(HttpStatus.FORBIDDEN);
        assertThat(mvc.post()
                        .uri("/api/session")
                        .header("Host", "127.0.0.1:7779")
                        .with(request -> {
                            request.setRemoteAddr("192.168.1.20");
                            return request;
                        }))
                .hasStatus(HttpStatus.FORBIDDEN);
    }

    @Test
    void theExemptionIsOnlyForPostOnThatPath() {
        assertThat(mvc.post().uri("/api/session/").header("Host", "127.0.0.1:7779"))
                .hasStatus(HttpStatus.FORBIDDEN);
        assertThat(mvc.post().uri("/api/sessions").header("Host", "127.0.0.1:7779"))
                .hasStatus(HttpStatus.FORBIDDEN);
        assertThat(mvc.put().uri("/api/session").header("Host", "127.0.0.1:7779"))
                .hasStatus(HttpStatus.FORBIDDEN);
        assertThat(mvc.delete().uri("/api/session").header("Host", "127.0.0.1:7779"))
                .hasStatus(HttpStatus.FORBIDDEN);
    }
}
