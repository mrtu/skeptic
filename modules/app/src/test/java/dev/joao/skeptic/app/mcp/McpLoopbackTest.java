package dev.joao.skeptic.app.mcp;

import static dev.joao.skeptic.app.mcp.McpTestBeans.SCOPE_A;
import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.mcp.auth.BearerToken;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

/** Only this machine may call {@code /mcp}: the peer address decides, not headers, and a valid token doesn't help. */
class McpLoopbackTest extends McpHttpTests {

    @Test
    void loopbackPeersAreServed() {
        BearerToken token = token(SCOPE_A);

        assertThat(from("127.0.0.1", token).getResponse().getStatus()).isEqualTo(200);
        assertThat(from("127.8.9.10", token).getResponse().getStatus()).isEqualTo(200);
        assertThat(from("::1", token).getResponse().getStatus()).isEqualTo(200);
        assertThat(from("0:0:0:0:0:0:0:1", token).getResponse().getStatus()).isEqualTo(200);
    }

    @Test
    void aNonLoopbackPeerIsRefusedEvenWithAValidToken() {
        BearerToken token = token(SCOPE_A);

        for (String address : new String[] {"10.0.0.5", "192.168.1.20", "0.0.0.0", "fe80::1", "2001:db8::1", ""}) {
            MvcTestResult result = from(address, token);
            assertThat(result.getResponse().getStatus()).as(address).isEqualTo(403);
            assertThat(text(result)).as(address).isEmpty();
        }
    }

    @Test
    void forwardingHeadersDoNotMakeARemotePeerLocal() {
        MvcTestResult result = mvc.post()
                .uri(McpController.PATH)
                .with(request -> {
                    request.setRemoteAddr("10.0.0.5");
                    return request;
                })
                .header("Host", "127.0.0.1:7779")
                .header("X-Forwarded-For", "127.0.0.1")
                .header("X-Real-IP", "127.0.0.1")
                .header("Forwarded", "for=127.0.0.1")
                .header("Authorization", "Bearer " + token(SCOPE_A).value())
                .contentType(MediaType.APPLICATION_JSON)
                .content(toolsList())
                .exchange();

        assertThat(result.getResponse().getStatus()).isEqualTo(403);
    }

    @Test
    void aForeignHostOrOriginIsRefusedEvenWithAValidToken() {
        BearerToken token = token(SCOPE_A);

        assertThat(mvc.post()
                        .uri(McpController.PATH)
                        .header("Host", "evil.example:7779")
                        .header("Authorization", "Bearer " + token.value())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(toolsList())
                        .exchange()
                        .getResponse()
                        .getStatus())
                .isEqualTo(403);
        assertThat(mvc.post()
                        .uri(McpController.PATH)
                        .header("Host", "127.0.0.1:7779")
                        .header("Origin", "https://evil.example")
                        .header("Authorization", "Bearer " + token.value())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(toolsList())
                        .exchange()
                        .getResponse()
                        .getStatus())
                .isEqualTo(403);
    }

    @Test
    void onlyAddressLiteralsCount() {
        assertThat(McpController.fromLoopback("127.0.0.1")).isTrue();
        assertThat(McpController.fromLoopback("::ffff:127.0.0.1")).isTrue();
        assertThat(McpController.fromLoopback("localhost")).isFalse();
        assertThat(McpController.fromLoopback("10.0.0.1")).isFalse();
        assertThat(McpController.fromLoopback("::ffff:10.0.0.1")).isFalse();
        assertThat(McpController.fromLoopback("")).isFalse();
        assertThat(McpController.fromLoopback(null)).isFalse();
    }

    private MvcTestResult from(String address, BearerToken token) {
        return mvc.post()
                .uri(McpController.PATH)
                .with(request -> {
                    request.setRemoteAddr(address);
                    return request;
                })
                .header("Host", "127.0.0.1:7779")
                .header("Authorization", "Bearer " + token.value())
                .contentType(MediaType.APPLICATION_JSON)
                .content(toolsList())
                .exchange();
    }
}
