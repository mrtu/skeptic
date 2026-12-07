package dev.joao.skeptic.app.mcp;

import static dev.joao.skeptic.app.mcp.McpTestBeans.GIT;
import static dev.joao.skeptic.app.mcp.McpTestBeans.SCOPE_A;
import static dev.joao.skeptic.app.mcp.McpTestBeans.SCOPE_B;
import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.mcp.auth.BearerToken;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/** The token decides the scope. A token for PR A can't read PR B, whatever the arguments say. */
class McpScopingTest extends McpHttpTests {

    @Test
    void eachTokenReadsItsOwnPr() {
        JsonNode a = callResult(post(token(SCOPE_A), toolsCall("github_pr", args())));
        JsonNode b = callResult(post(token(SCOPE_B), toolsCall("github_pr", args())));

        assertThat(a.get("isError").asBoolean()).isFalse();
        assertThat(a.at("/structuredContent/number").asInt()).isEqualTo(1);
        assertThat(a.at("/structuredContent/title").asString()).isEqualTo("Title of A");
        assertThat(a.toString()).doesNotContain("Title of B");
        assertThat(b.at("/structuredContent/number").asInt()).isEqualTo(2);
        assertThat(b.toString()).doesNotContain("Title of A");
    }

    @Test
    void aTokenForPrACannotReadPrB() {
        BearerToken tokenA = token(SCOPE_A);

        JsonNode namedPr = callResult(post(tokenA, toolsCall("github_pr", args().put("number", 2))));
        assertThat(namedPr.get("isError").asBoolean()).isTrue();
        assertThat(namedPr.toString()).doesNotContain("Title of B");

        JsonNode namedCommit = callResult(post(
                tokenA,
                toolsCall(
                        "source",
                        args().put("path", "only-in-b.txt")
                                .put("side", "HEAD")
                                .put("commit", GIT.sha("b").hex()))));
        assertThat(namedCommit.get("isError").asBoolean()).isTrue();
        assertThat(namedCommit.toString()).doesNotContain("secret of B");

        JsonNode fileOfB = callResult(post(
                tokenA, toolsCall("source", args().put("path", "only-in-b.txt").put("side", "HEAD"))));
        assertThat(fileOfB.get("isError").asBoolean()).isTrue();
        assertThat(fileOfB.toString()).doesNotContain("secret of B");

        JsonNode fileOfA = callResult(post(
                tokenA, toolsCall("source", args().put("path", "only-in-a.txt").put("side", "HEAD"))));
        assertThat(fileOfA.get("isError").asBoolean()).isFalse();
        assertThat(fileOfA.toString()).contains("secret of A");
    }

    @Test
    void theSameFileReadsDifferentlyPerToken() {
        JsonNode viaB = callResult(post(
                token(SCOPE_B),
                toolsCall("source", args().put("path", "only-in-b.txt").put("side", "HEAD"))));
        JsonNode viaA = callResult(post(
                token(SCOPE_A),
                toolsCall("source", args().put("path", "only-in-b.txt").put("side", "HEAD"))));

        assertThat(viaB.toString()).contains("secret of B");
        assertThat(viaA.toString()).doesNotContain("secret of B");
    }

    @Test
    void submitToolsAreServedAndCheckAnchorsAgainstTheTokensCommits() {
        BearerToken tokenA = token(SCOPE_A);

        JsonNode plain = callResult(
                post(tokenA, toolsCall("submit_hint", args().put("kind", "risk").put("text", "check the retry"))));
        assertThat(plain.get("isError").asBoolean()).as(plain.toString()).isFalse();
        assertThat(plain.at("/structuredContent/status").asString()).isEqualTo("accepted");

        JsonNode anchoredInB =
                callResult(post(tokenA, toolsCall("submit_hint", hintAnchoredTo("only-in-b.txt", "secret of B"))));
        assertThat(anchoredInB.at("/structuredContent/status").asString()).isEqualTo("rejected");
        assertThat(anchoredInB.at("/structuredContent/errors").toString()).contains("only-in-b.txt");

        JsonNode anchoredInA =
                callResult(post(tokenA, toolsCall("submit_hint", hintAnchoredTo("only-in-a.txt", "secret of A"))));
        assertThat(anchoredInA.at("/structuredContent/status").asString()).isEqualTo("accepted");
    }

    @Test
    void overlayProposalToolsAreNotServedBeforeM4() {
        JsonNode response = json(post(
                token(SCOPE_A),
                toolsCall(
                        "overlay_flag",
                        args().put("module", "m").put("symbol", "a.B#c()").put("note", "n"))));

        assertThat(response.has("result")).isFalse();
        assertThat(response.at("/error/code").asInt()).isEqualTo(McpProtocol.INVALID_PARAMS);
    }

    private static tools.jackson.databind.node.ObjectNode hintAnchoredTo(String path, String quoted) {
        var args = args().put("kind", "risk").put("text", "look here");
        args.putObject("anchor")
                .put("side", "HEAD")
                .put("path", path)
                .put("start", 1)
                .put("end", 1)
                .put("quoted", quoted)
                .put("role", "primary");
        return args;
    }
}
