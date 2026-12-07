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
class SessionTokenFilterTest {

    @Autowired
    MockMvcTester mvc;

    @Test
    void getRequestsDoNotNeedSessionToken() {
        // GET requests pass through without the session token
        assertThat(mvc.get().uri("/api/meta").header("Host", "127.0.0.1:7779")).hasStatusOk();
    }

    @Test
    void headRequestsDoNotNeedSessionToken() {
        // HEAD requests pass through without the session token
        assertThat(mvc.head().uri("/api/meta").header("Host", "127.0.0.1:7779")).hasStatusOk();
    }

    @Test
    void postRequestsNeedSessionToken() {
        // POST without token is forbidden
        assertThat(mvc.post().uri("/api/meta").header("Host", "127.0.0.1:7779")).hasStatus(HttpStatus.FORBIDDEN);

        // POST with correct token passes (would be 405 METHOD_NOT_ALLOWED as there's no handler)
        assertThat(mvc.post()
                        .uri("/api/meta")
                        .header("Host", "127.0.0.1:7779")
                        .header(SessionTokenFilter.HEADER, SessionTokenFilter.getSessionToken()))
                .hasStatus(HttpStatus.METHOD_NOT_ALLOWED);
    }

    @Test
    void putRequestsNeedSessionToken() {
        assertThat(mvc.put().uri("/api/meta").header("Host", "127.0.0.1:7779")).hasStatus(HttpStatus.FORBIDDEN);

        assertThat(mvc.put()
                        .uri("/api/meta")
                        .header("Host", "127.0.0.1:7779")
                        .header(SessionTokenFilter.HEADER, SessionTokenFilter.getSessionToken()))
                .hasStatus(HttpStatus.METHOD_NOT_ALLOWED);
    }

    @Test
    void patchRequestsNeedSessionToken() {
        assertThat(mvc.patch().uri("/api/meta").header("Host", "127.0.0.1:7779"))
                .hasStatus(HttpStatus.FORBIDDEN);

        assertThat(mvc.patch()
                        .uri("/api/meta")
                        .header("Host", "127.0.0.1:7779")
                        .header(SessionTokenFilter.HEADER, SessionTokenFilter.getSessionToken()))
                .hasStatus(HttpStatus.METHOD_NOT_ALLOWED);
    }

    @Test
    void deleteRequestsNeedSessionToken() {
        assertThat(mvc.delete().uri("/api/meta").header("Host", "127.0.0.1:7779"))
                .hasStatus(HttpStatus.FORBIDDEN);

        assertThat(mvc.delete()
                        .uri("/api/meta")
                        .header("Host", "127.0.0.1:7779")
                        .header(SessionTokenFilter.HEADER, SessionTokenFilter.getSessionToken()))
                .hasStatus(HttpStatus.METHOD_NOT_ALLOWED);
    }

    @Test
    void mcpPathIsExempt() {
        // /mcp doesn't need the session token (has its own bearer token check)
        assertThat(mvc.post().uri("/mcp").header("Host", "127.0.0.1:7779"))
                .hasStatus(
                        HttpStatus.UNAUTHORIZED); // passed the filters, refused by McpController for want of a bearer
        // token
        // Only /mcp itself: anything else that changes state needs the session token
        assertThat(mvc.post().uri("/mcp/endpoint").header("Host", "127.0.0.1:7779"))
                .hasStatus(HttpStatus.FORBIDDEN);
        assertThat(mvc.post().uri("/elsewhere").header("Host", "127.0.0.1:7779"))
                .hasStatus(HttpStatus.FORBIDDEN);
    }

    @Test
    void wrongTokenIsForbidden() {
        assertThat(mvc.post()
                        .uri("/api/meta")
                        .header("Host", "127.0.0.1:7779")
                        .header(SessionTokenFilter.HEADER, "wrong-token"))
                .hasStatus(HttpStatus.FORBIDDEN);
    }
}
