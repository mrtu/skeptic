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
        // GET requests don't need the session token
        assertThat(mvc.get().uri("/api/meta").header("Host", "127.0.0.1:7779")).hasStatusOk();
        assertThat(mvc.get().uri("/api/meta").header("Host", "localhost:7779")).hasStatusOk();
        assertThat(mvc.get().uri("/api/meta").header("Host", "[::1]:7779")).hasStatusOk();
    }

    @Test
    void aPeerOnAnotherMachineIsForbiddenWhateverHostItNames() {
        // server.address overridden to a LAN address: the peer, not the Host header, says where the request came from
        for (String peer : java.util.List.of("192.168.1.20", "10.0.0.1", "::ffff:192.168.1.20", "fe80::1", "")) {
            assertThat(mvc.get()
                            .uri("/api/meta")
                            .header("Host", "localhost:7779")
                            .with(request -> {
                                request.setRemoteAddr(peer);
                                return request;
                            }))
                    .as(peer)
                    .hasStatus(HttpStatus.FORBIDDEN);
        }
        for (String peer : java.util.List.of("127.0.0.1", "127.0.0.2", "::1", "0:0:0:0:0:0:0:1")) {
            assertThat(mvc.get()
                            .uri("/api/meta")
                            .header("Host", "localhost:7779")
                            .with(request -> {
                                request.setRemoteAddr(peer);
                                return request;
                            }))
                    .as(peer)
                    .hasStatusOk();
        }
        assertThat(LoopbackOnlyFilter.isLoopbackPeer(null)).isFalse();
        assertThat(LoopbackOnlyFilter.isLoopbackPeer("localhost"))
                .as("a name, not an address")
                .isFalse();
    }

    @Test
    void withoutAHostHeaderTheServerNameDecides() {
        // GET requests don't need the session token
        assertThat(mvc.get().uri("http://127.0.0.1/api/meta")).hasStatusOk();
        assertThat(mvc.get().uri("http://evil.example/api/meta")).hasStatus(HttpStatus.FORBIDDEN);
    }

    @Test
    void readsFromAnotherOriginAreForbidden() {
        // a cross-origin read can't see the response without CORS, which Skeptic never grants
        // Origin header on GET is checked by LoopbackOnlyFilter
        assertThat(mvc.get().uri("/api/meta").header("Host", "127.0.0.1:7779").header("Origin", "https://evil.example"))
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

    /**
     * X3, as {@code contracts/openapi.yaml} now says: any loopback host and port in {@code Host} and {@code Origin},
     * so the Vite dev server's proxy works, and a browser page on another local port is refused on
     * {@code Sec-Fetch-Site}.
     */
    @Test
    void anyLoopbackPortPassesButAPageOnAnotherLocalPortIsRefused() {
        assertThat(mvc.get().uri("/api/meta").header("Host", "localhost:8080")).hasStatusOk();
        assertThat(mvc.get().uri("/api/meta").header("Host", "127.0.0.1:7779").header("Origin", "http://[::1]:5173"))
                .hasStatusOk();
        assertThat(write().header("Origin", "http://localhost:3000").header("Sec-Fetch-Site", "same-site"))
                .hasStatus(HttpStatus.FORBIDDEN);
    }

    @Test
    void writeFromAnotherSiteIsForbiddenEvenWithTheHeader() {
        assertThat(write().header("Origin", "https://evil.example")).hasStatus(HttpStatus.FORBIDDEN);
        assertThat(write().header("Origin", "null")).hasStatus(HttpStatus.FORBIDDEN);
        assertThat(write().header("Sec-Fetch-Site", "cross-site")).hasStatus(HttpStatus.FORBIDDEN);
    }

    @Test
    void requestsWithoutOriginOrSecFetchPass() {
        // Local processes (curl, bin/skeptic, claude) don't send Origin or Sec-Fetch-* headers.
        // The Host check stops DNS rebinding, so these are safe to allow.
        assertThat(mvc.get().uri("/api/meta").header("Host", "127.0.0.1:7779")).hasStatusOk();
        assertThat(mvc.get().uri("/mcp/endpoint").header("Host", "127.0.0.1:7779"))
                .hasStatus(HttpStatus.NOT_FOUND); // no handler, but passed the filter
    }

    @Test
    void secFetchSiteSameSiteIsRejected() {
        // Only same-origin and none (not sent) are allowed; same-site is rejected
        assertThat(mvc.get().uri("/api/meta").header("Host", "127.0.0.1:7779").header("Sec-Fetch-Site", "same-site"))
                .hasStatus(HttpStatus.FORBIDDEN);
    }

    @Test
    void secFetchSiteNoneIsAllowed() {
        // Sec-Fetch-Site: none is explicitly allowed (browser navigation)
        assertThat(mvc.get().uri("/api/meta").header("Host", "127.0.0.1:7779").header("Sec-Fetch-Site", "none"))
                .hasStatusOk();
    }

    @Test
    void mcpEndpointsAreProtected() {
        // /mcp also gets Origin and Sec-Fetch-Site checks
        assertThat(mvc.post().uri("/mcp").header("Host", "127.0.0.1:7779").header("Origin", "https://evil.example"))
                .hasStatus(HttpStatus.FORBIDDEN);

        assertThat(mvc.post().uri("/mcp").header("Host", "127.0.0.1:7779").header("Sec-Fetch-Site", "cross-site"))
                .hasStatus(HttpStatus.FORBIDDEN);

        // Without Origin or Sec-Fetch-*, passes the loopback filter (claude's behaviour)
        assertThat(mvc.post().uri("/mcp").header("Host", "127.0.0.1:7779"))
                .hasStatus(
                        HttpStatus.UNAUTHORIZED); // passed the filters, refused by McpController for want of a bearer
        // token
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
