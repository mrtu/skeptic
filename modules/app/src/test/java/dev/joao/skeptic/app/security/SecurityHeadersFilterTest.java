package dev.joao.skeptic.app.security;

import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.app.config.SkepticProperties;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.assertj.MockMvcTester;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class SecurityHeadersFilterTest {

    @Autowired
    MockMvcTester mvc;

    @Autowired
    SkepticProperties properties;

    @Test
    void securityHeadersOnSuccessfulResponse() {
        // GET requests don't need session token and /api/meta returns 200
        var result = mvc.get().uri("/api/meta").header("Host", "127.0.0.1:7779");
        assertThat(result).hasStatusOk();
        assertHeaders(result);
    }

    @Test
    void securityHeadersOnMethodNotAllowed() {
        // POST with correct token to an endpoint that only supports GET - 405 not 403
        var result = mvc.post()
                .uri("/api/meta")
                .header("Host", "127.0.0.1:7779")
                .header(SessionTokenFilter.HEADER, SessionTokenFilter.getSessionToken());
        assertThat(result).hasStatus(405); // Method not allowed
        assertHeaders(result);
    }

    @Test
    void securityHeadersOnRejectedRequest() {
        // Rejected by LoopbackOnlyFilter (cross-site Origin) - must still carry security headers
        var result =
                mvc.get().uri("/api/meta").header("Host", "127.0.0.1:7779").header("Origin", "https://evil.example");
        assertThat(result).hasStatus(403);
        assertHeaders(result);
    }

    @Test
    void securityHeadersOnSpaFallback() {
        // SPA fallback serves index.html for non-API paths
        var result = mvc.get().uri("/prs/1").header("Host", "127.0.0.1:7779");
        // May be 404 if SPA controller not implemented yet, but should have headers
        assertHeaders(result);
    }

    @Test
    void cspMatchesContract() throws Exception {
        // Find the project root (where contracts/ lives)
        Path projectRoot = Path.of(".").toAbsolutePath();
        while (projectRoot != null && !Files.exists(projectRoot.resolve("contracts/csp.txt"))) {
            projectRoot = projectRoot.getParent();
        }
        assertThat(projectRoot).as("Project root with contracts/csp.txt").isNotNull();

        Path contractCsp = projectRoot.resolve("contracts/csp.txt");
        String contractValue = Files.readString(contractCsp).strip();
        String configuredValue = properties.security().contentSecurityPolicy().strip();

        assertThat(configuredValue)
                .as("CSP in application.yml must match contracts/csp.txt byte for byte")
                .isEqualTo(contractValue);
    }

    private void assertHeaders(MockMvcTester.MockMvcRequestBuilder request) {
        assertThat(request)
                .hasHeader("Content-Security-Policy", properties.security().contentSecurityPolicy())
                .hasHeader("X-Content-Type-Options", "nosniff")
                .hasHeader("Referrer-Policy", "no-referrer")
                .hasHeader("X-Frame-Options", "DENY")
                .hasHeader("Cross-Origin-Opener-Policy", "same-origin");
    }
}
