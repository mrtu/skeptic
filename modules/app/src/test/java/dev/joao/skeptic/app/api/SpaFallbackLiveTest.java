package dev.joao.skeptic.app.api;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

/**
 * The UI is served through a real Tomcat (wave M3 review X-1): MockMvc records a forward without following it, so it
 * never saw the fallback forward {@code /index.html} to itself until the stack overflowed. The test classpath carries a
 * two-file stand-in for the frontend bundle.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
class SpaFallbackLiveTest {

    private static final String PAGE = "skeptic-spa-test";

    @Value("${local.server.port}")
    int port;

    @ParameterizedTest
    @ValueSource(
            strings = {
                "/",
                "/index.html",
                "/prs/1",
                "/jobs",
                "/jobs/01JABCDEFGHJKMNPQRSTVWXYZ0",
                "/code/0123456789abcdef0123456789abcdef01234567/polymon/src/main/java/a/B.java",
                // The header links it on every page: a reload or a direct open is the page too (wave M3b review, NC-1)
                "/dev/monaco",
            })
    void everyClientRouteGetsThePage(String path) throws IOException {
        Response r = get(path);
        assertThat(r.status()).as(path).isEqualTo(200);
        assertThat(r.body()).as(path).contains(PAGE);
    }

    @Test
    void anAssetIsServedAsItself() throws IOException {
        Response r = get("/assets/app-test.js");
        assertThat(r.status()).isEqualTo(200);
        assertThat(r.body()).contains("skeptic-asset-test").doesNotContain(PAGE);
    }

    @Test
    void aMissingAssetIsNotFoundRatherThanThePage() throws IOException {
        Response r = get("/assets/nope.js");
        assertThat(r.status()).isEqualTo(404);
        assertThat(r.body()).doesNotContain(PAGE);
    }

    @Test
    void anUnknownApiPathIsNotThePage() throws IOException {
        Response r = get("/api/nope");
        assertThat(r.status()).isEqualTo(404);
        assertThat(r.body()).doesNotContain(PAGE);
    }

    private record Response(int status, String body) {}

    private Response get(String path) throws IOException {
        try (Socket socket = new Socket(InetAddress.getLoopbackAddress(), port)) {
            OutputStream out = socket.getOutputStream();
            String request = "GET " + path + " HTTP/1.1\r\nHost: 127.0.0.1:" + port
                    + "\r\nSec-Fetch-Site: same-origin\r\nConnection: close\r\n\r\n";
            out.write(request.getBytes(StandardCharsets.US_ASCII));
            out.flush();
            InputStream in = socket.getInputStream();
            String all = new String(in.readAllBytes(), StandardCharsets.UTF_8);
            int status = Integer.parseInt(all.substring(9, 12));
            int split = all.indexOf("\r\n\r\n");
            return new Response(status, split < 0 ? "" : all.substring(split + 4));
        }
    }
}
