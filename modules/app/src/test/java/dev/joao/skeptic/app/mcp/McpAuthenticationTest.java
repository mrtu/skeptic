package dev.joao.skeptic.app.mcp;

import static dev.joao.skeptic.app.mcp.McpTestBeans.SCOPE_A;
import static dev.joao.skeptic.app.mcp.McpTestBeans.SCOPE_B;
import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.mcp.auth.BearerToken;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

/**
 * Every request needs one valid job token. Missing, malformed, unknown, expired and revoked tokens all get the same
 * bare 401, and no token value reaches a response or the log.
 */
@ExtendWith(OutputCaptureExtension.class)
class McpAuthenticationTest extends McpHttpTests {

    @Test
    void aValidTokenIsServed() {
        MvcTestResult result = post(token(SCOPE_A), toolsList());

        assertThat(result.getResponse().getStatus()).isEqualTo(200);
        assertThat(json(result).at("/result/tools").size()).isPositive();
    }

    @Test
    void aMissingTokenIsRefused() {
        MvcTestResult result = mvc.post()
                .uri(McpController.PATH)
                .header("Host", "127.0.0.1:7779")
                .contentType(MediaType.APPLICATION_JSON)
                .content(toolsList())
                .exchange();

        assertRefused(result);
    }

    @Test
    void malformedHeadersAreRefusedEvenAroundAValidToken() {
        String valid = token(SCOPE_A).value();
        List<String> malformed = List.of(
                "",
                "Bearer",
                "Bearer ",
                "Basic " + valid,
                "Token " + valid,
                valid,
                "Bearer  " + valid,
                "Bearer " + valid + " ",
                " Bearer " + valid,
                "Bearer " + valid + "A",
                "Bearer " + valid.substring(1),
                "Bearer " + valid.substring(0, 42) + ".",
                "Bearer " + valid.substring(0, 42) + "=",
                "Bearer " + valid.substring(0, 42) + "é",
                "Bearer " + valid + "\tx");

        for (String header : malformed) {
            assertRefused(post(header, toolsList()));
        }
    }

    @Test
    void theSchemeIsCaseInsensitiveButTheTokenIsNot() {
        BearerToken token = token(SCOPE_A);

        assertThat(post("bearer " + token.value(), toolsList()).getResponse().getStatus())
                .isEqualTo(200);
        assertThat(post("BEARER " + token.value(), toolsList()).getResponse().getStatus())
                .isEqualTo(200);
        assertRefused(post("Bearer " + swapCase(token.value()), toolsList()));
    }

    @Test
    void twoAuthorizationHeadersAreRefusedEvenWhenBothAreValid() {
        BearerToken a = token(SCOPE_A);
        BearerToken b = token(SCOPE_B);

        MvcTestResult result = mvc.post()
                .uri(McpController.PATH)
                .header("Host", "127.0.0.1:7779")
                .header("Authorization", "Bearer " + a.value(), "Bearer " + b.value())
                .contentType(MediaType.APPLICATION_JSON)
                .content(toolsList())
                .exchange();

        assertRefused(result);
    }

    @Test
    void anUnknownTokenIsRefused() {
        BearerToken issued = token(SCOPE_A);
        String unknown = "A".repeat(43);
        String forged = issued.value().substring(0, 42) + (issued.value().endsWith("B") ? "C" : "B");

        assertRefused(post("Bearer " + unknown, toolsList()));
        assertRefused(post("Bearer " + forged, toolsList()));
    }

    @Test
    void anExpiredTokenIsRefused() {
        // A validity already over: the issuer's boundary is in TokenIssuerImplTest, on a fake monotonic source
        BearerToken token = issuer.issue(SCOPE_A, Duration.ofSeconds(-1));

        assertRefused(post(token, toolsList()));
    }

    /**
     * X4-1: the run's maximum duration is measured on a monotonic source that stops while the Mac sleeps, so its
     * token must be too. A wall clock that jumps four hours past the token's validity (the lid was closed) leaves the
     * token valid.
     */
    @Test
    void aTokenStaysValidWhenTheWallClockJumpsPastItsValidity() {
        BearerToken token = issuer.issue(SCOPE_A, Duration.ofHours(1));

        clock.advance(Duration.ofHours(4));

        assertThat(post(token, toolsList()).getResponse().getStatus()).isEqualTo(200);
    }

    @Test
    void aRevokedTokenIsRefused() {
        BearerToken token = token(SCOPE_A);
        BearerToken other = token(SCOPE_A);
        assertThat(post(token, toolsList()).getResponse().getStatus()).isEqualTo(200);

        issuer.revoke(token);

        assertRefused(post(token, toolsList()));
        assertThat(post(other, toolsList()).getResponse().getStatus()).isEqualTo(200);
    }

    @Test
    void revokingAJobRefusesAllItsTokensAndNoOtherJobs() {
        BearerToken first = token(SCOPE_A);
        BearerToken second = token(SCOPE_A);
        BearerToken otherJob = token(SCOPE_B);

        issuer.revokeAll(SCOPE_A);

        assertRefused(post(first, toolsList()));
        assertRefused(post(second, toolsList()));
        assertThat(post(otherJob, toolsList()).getResponse().getStatus()).isEqualTo(200);
    }

    @Test
    void theTokenIsCheckedBeforeTheMethodTheContentTypeAndTheBody() {
        assertRefused(mvc.get()
                .uri(McpController.PATH)
                .header("Host", "127.0.0.1:7779")
                .exchange());
        assertRefused(mvc.post()
                .uri(McpController.PATH)
                .header("Host", "127.0.0.1:7779")
                .contentType(MediaType.TEXT_PLAIN)
                .content("x".repeat(70_000))
                .exchange());
        assertRefused(post("Bearer " + "A".repeat(43), "not json"));
    }

    @Test
    void refusalsAreIndistinguishable() {
        BearerToken expired = issuer.issue(SCOPE_A, Duration.ofSeconds(-1));
        BearerToken revoked = token(SCOPE_A);
        issuer.revoke(revoked);

        List<MvcTestResult> results = new ArrayList<>();
        results.add(post("Bearer x", toolsList()));
        results.add(post("Bearer " + "A".repeat(43), toolsList()));
        results.add(post(expired, toolsList()));
        results.add(post(revoked, toolsList()));

        MvcTestResult first = results.getFirst();
        for (MvcTestResult result : results) {
            assertRefused(result);
            assertThat(result.getResponse().getHeaderNames())
                    .containsExactlyInAnyOrderElementsOf(first.getResponse().getHeaderNames());
            assertThat(text(result)).isEqualTo(text(first));
        }
    }

    @Test
    void tokenValuesNeverReachResponsesOrTheLog(CapturedOutput output) {
        BearerToken valid = token(SCOPE_A);
        BearerToken revoked = token(SCOPE_B);
        issuer.revoke(revoked);
        String malformed = valid.value() + "!";

        List<MvcTestResult> results = List.of(
                post(valid, toolsList()),
                post(valid, toolsCall("github_pr", args())),
                post(valid, toolsCall("github_pr", args().put("token", valid.value()))),
                post(valid, toolsCall("no_such_tool", args())),
                post(valid, "{broken"),
                post(revoked, toolsList()),
                post("Bearer " + malformed, toolsList()));

        for (MvcTestResult result : results) {
            assertThat(text(result)).doesNotContain(valid.value(), revoked.value());
        }
        assertThat(output.getAll())
                .contains("Refused POST /mcp: token not_valid")
                .contains("Refused POST /mcp: token malformed")
                .doesNotContain(valid.value(), revoked.value(), valid.value().substring(0, 8));
    }

    private static void assertRefused(MvcTestResult result) {
        assertThat(result.getResponse().getStatus()).isEqualTo(401);
        assertThat(result.getResponse().getHeader("WWW-Authenticate")).isEqualTo("Bearer");
        assertThat(result.getResponse().getContentAsByteArray()).isEmpty();
    }

    private static String swapCase(String value) {
        StringBuilder swapped = new StringBuilder();
        for (char c : value.toCharArray()) {
            swapped.append(Character.isUpperCase(c) ? Character.toLowerCase(c) : Character.toUpperCase(c));
        }
        return swapped.toString();
    }
}
