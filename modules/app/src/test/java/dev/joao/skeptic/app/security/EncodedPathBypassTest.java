package dev.joao.skeptic.app.security;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

/**
 * Percent-encoded paths must not skip the filters (security review of APP-5): Tomcat hands the filters the raw URI,
 * while Spring routes on the decoded one, so {@code /%61pi/...} reaches {@code /api/...}. Raw sockets, because
 * MockMvc does not decode paths like Tomcat.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
class EncodedPathBypassTest {

    @Value("${local.server.port}")
    int port;

    @Test
    void anEncodedApiPathStillNeedsTheSessionToken() throws IOException {
        assertThat(status("POST", "/%61pi/meta", "")).isEqualTo(403);
        assertThat(status("POST", "/api/meta", "")).isEqualTo(403);
    }

    @Test
    void crossSiteRequestsAreRefusedOnEveryPath() throws IOException {
        String crossSite = "Origin: https://evil.example\r\nSec-Fetch-Site: cross-site\r\n";
        String token = SessionTokenFilter.HEADER + ": " + SessionTokenFilter.getSessionToken() + "\r\n";
        assertThat(status("POST", "/%61pi/meta", crossSite + token)).isEqualTo(403);
        assertThat(status("POST", "/%6Dcp", crossSite)).isEqualTo(403);
        assertThat(status("GET", "/%61pi/meta", crossSite)).isEqualTo(403);
        assertThat(status("GET", "/", crossSite)).isEqualTo(403);
    }

    @Test
    void sameOriginRequestsStillPass() throws IOException {
        assertThat(status("GET", "/api/meta", "Sec-Fetch-Site: same-origin\r\n"))
                .isEqualTo(200);
    }

    private int status(String method, String path, String headers) throws IOException {
        try (Socket socket = new Socket(InetAddress.getLoopbackAddress(), port)) {
            OutputStream out = socket.getOutputStream();
            String request = method + " " + path + " HTTP/1.1\r\nHost: 127.0.0.1:" + port + "\r\n" + headers
                    + "Content-Length: 0\r\nConnection: close\r\n\r\n";
            out.write(request.getBytes(StandardCharsets.US_ASCII));
            out.flush();
            InputStream in = socket.getInputStream();
            String head = new String(in.readNBytes(12), StandardCharsets.US_ASCII);
            return Integer.parseInt(head.substring(9, 12));
        }
    }
}
