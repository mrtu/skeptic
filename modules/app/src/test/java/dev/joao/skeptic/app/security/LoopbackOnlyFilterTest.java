package dev.joao.skeptic.app.security;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpStatus;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.assertj.MockMvcTester;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class LoopbackOnlyFilterTest {

    // No POST handler exists here, so 405 shows a request got through the filter
    private static final String WRITE = "/api/meta";

    @Autowired
    MockMvcTester mvc;

    @Test
    void readsFromLoopbackHostsPass() {
        String token = SessionTokenFilter.getSessionToken();
        assertThat(mvc.get().uri("/api/meta").header("Host", "127.0.0.1:7779").header(SessionTokenFilter.HEADER, token))
                .hasStatusOk();
        assertThat(mvc.get().uri("/api/meta").header("Host", "localhost:7779").header(SessionTokenFilter.HEADER, token))
                .hasStatusOk();
        assertThat(mvc.get().uri("/api/meta").header("Host", "[::1]:7779").header(SessionTokenFilter.HEADER, token))
                .hasStatusOk();
    }

    @Test
    void withoutAHostHeaderTheServerNameDecides() {
        String token = SessionTokenFilter.getSessionToken();
        assertThat(mvc.get().uri("http://127.0.0.1/api/meta").header(SessionTokenFilter.HEADER, token))
                .hasStatusOk();
        assertThat(mvc.get().uri("http://evil.example/api/meta").header(SessionTokenFilter.HEADER, token))
                .hasStatus(HttpStatus.FORBIDDEN);
    }

    @Test
    void readsFromAnotherOriginPass() {
        // a cross-origin read can't see the response without CORS, which Skeptic never grants
        // Origin header on GET is checked by LoopbackOnlyFilter, session token by SessionTokenFilter
        String token = SessionTokenFilter.getSessionToken();
        assertThat(mvc.get()
                        .uri("/api/meta")
                        .header("Host", "127.0.0.1:7779")
                        .header("Origin", "https://evil.example")
                        .header(SessionTokenFilter.HEADER, token))
                .hasStatus(HttpStatus.FORBIDDEN);
    }

    @Test
    void foreignHostIsForbidden() {
        // what a DNS rebinding page sends once its name resolves to 127.0.0.1
        assertThat(mvc.get().uri("/api/meta").header("Host", "evil.example:7779"))
                .hasStatus(HttpStatus.FORBIDDEN);
        assertThat(mvc.get().uri("/").header("Host", "localhost.evil.example")).hasStatus(HttpStatus.FORBIDDEN);
    }

    @Test
    void writeWithoutTheHeaderIsForbidden() {
        // Without session token
        assertThat(mvc.post().uri(WRITE).header("Host", "127.0.0.1:7779")).hasStatus(HttpStatus.FORBIDDEN);
        // With wrong session token
        assertThat(mvc.post()
                        .uri(WRITE)
                        .header("Host", "127.0.0.1:7779")
                        .header(SessionTokenFilter.HEADER, "wrong-token"))
                .hasStatus(HttpStatus.FORBIDDEN);
    }

    @Test
    void writeWithTheHeaderFromLoopbackPasses() {
        assertThat(write().header("Origin", "http://127.0.0.1:7779").header("Sec-Fetch-Site", "same-origin"))
                .hasStatus(HttpStatus.METHOD_NOT_ALLOWED);
        assertThat(write().header("Origin", "http://localhost:5173")).hasStatus(HttpStatus.METHOD_NOT_ALLOWED);
        assertThat(write()).as("no Origin, as curl sends").hasStatus(HttpStatus.METHOD_NOT_ALLOWED);
    }

    @Test
    void writeFromAnotherSiteIsForbiddenEvenWithTheHeader() {
        assertThat(write().header("Origin", "https://evil.example")).hasStatus(HttpStatus.FORBIDDEN);
        assertThat(write().header("Origin", "null")).hasStatus(HttpStatus.FORBIDDEN);
        assertThat(write().header("Sec-Fetch-Site", "cross-site")).hasStatus(HttpStatus.FORBIDDEN);
    }

    @Test
    void hostnameDropsThePort() {
        assertThat(LoopbackOnlyFilter.hostname("127.0.0.1:7779")).isEqualTo("127.0.0.1");
        assertThat(LoopbackOnlyFilter.hostname("LocalHost")).isEqualTo("localhost");
        assertThat(LoopbackOnlyFilter.hostname("[::1]:7779")).isEqualTo("[::1]");
        assertThat(LoopbackOnlyFilter.hostname(null)).isEmpty();
    }

    private MockMvcTester.MockMvcRequestBuilder write() {
        return mvc.post()
                .uri(WRITE)
                .header("Host", "127.0.0.1:7779")
                .header(SessionTokenFilter.HEADER, SessionTokenFilter.getSessionToken());
    }
}
