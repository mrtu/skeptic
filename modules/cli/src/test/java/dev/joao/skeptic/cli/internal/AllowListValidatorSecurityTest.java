package dev.joao.skeptic.cli.internal;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/**
 * Tests for security findings from CLI-1 security review. Each test corresponds to a specific attack
 * vector found during review.
 */
final class AllowListValidatorSecurityTest {

    @Test
    void rejectsMinusXWithConcatenatedValue() {
        // Finding: -XPOST bypassed the check that only looked for separate -X argument
        Optional<String> error = AllowListValidator.validateGh(List.of("api", "repos/foo/bar", "-XPOST"));
        assertThat(error).isPresent();
        assertThat(error.get()).contains("POST");
    }

    @Test
    void rejectsMinusXEqualsPost() {
        // Finding: -X=POST bypassed the check
        Optional<String> error = AllowListValidator.validateGh(List.of("api", "repos/foo/bar", "-X=POST"));
        assertThat(error).isPresent();
        assertThat(error.get()).contains("POST");
    }

    @Test
    void rejectsMethodEqualsPost() {
        // Finding: --method=POST bypassed the check
        Optional<String> error = AllowListValidator.validateGh(List.of("api", "repos/foo/bar", "--method=POST"));
        assertThat(error).isPresent();
        assertThat(error.get()).contains("POST");
    }

    @Test
    void rejectsMethodPostLowercase() {
        // Finding: case variations
        Optional<String> error = AllowListValidator.validateGh(List.of("api", "repos/foo/bar", "--method", "post"));
        assertThat(error).isPresent();
        assertThat(error.get()).contains("POST");
    }

    @Test
    void rejectsPathTraversal() {
        // Finding: repos/../user/repos bypassed path check
        Optional<String> error = AllowListValidator.validateGh(List.of("api", "repos/../user/repos"));
        assertThat(error).isPresent();
        assertThat(error.get()).contains("traversal");
    }

    @Test
    void rejectsFieldFlagOnRestPath() {
        // Finding: -f on REST endpoint causes gh to switch to POST
        Optional<String> error = AllowListValidator.validateGh(List.of("api", "repos/foo/bar/issues", "-f", "title=x"));
        assertThat(error).isPresent();
        assertThat(error.get()).contains("-f");
    }

    @Test
    void rejectsRawFieldFlagOnRestPath() {
        // Finding: --raw-field on REST endpoint causes gh to switch to POST
        Optional<String> error =
                AllowListValidator.validateGh(List.of("api", "repos/foo/bar/issues", "--raw-field", "title=x"));
        assertThat(error).isPresent();
        assertThat(error.get()).contains("--raw-field");
    }

    @Test
    void rejectsInputFlag() {
        // Finding: --input could be used to send arbitrary JSON
        Optional<String> error = AllowListValidator.validateGh(List.of("api", "repos/foo/bar", "--input", "body.json"));
        assertThat(error).isPresent();
        assertThat(error.get()).contains("--input");
    }

    @Test
    void rejectsMethodOverrideHeader() {
        // Finding: X-HTTP-Method-Override header could bypass method check
        Optional<String> error =
                AllowListValidator.validateGh(List.of("api", "repos/foo/bar", "-H", "X-HTTP-Method-Override: POST"));
        assertThat(error).isPresent();
        assertThat(error.get()).contains("method-override");
    }

    @Test
    void rejectsGraphqlBlockStringHidingMutation() {
        // Finding: """...""" block string with mutation keyword was not detected
        String query = "\"\"\"mutation\"\"\" mutation { addComment(input:{}) { clientMutationId } }";
        Optional<String> error = AllowListValidator.validateGh(List.of("api", "graphql", "-f", "query=" + query));
        assertThat(error).isPresent();
        assertThat(error.get()).contains("mutation");
    }

    @Test
    void rejectsMultipleOperationsWithMutation() {
        // Finding: Multiple operations where one is a mutation
        String query = "query A { viewer { login } } mutation B { addStar(input:{}) { clientMutationId } }";
        Optional<String> error = AllowListValidator.validateGh(List.of("api", "graphql", "-f", "query=" + query));
        assertThat(error).isPresent();
        assertThat(error.get()).contains("mutation");
    }

    @Test
    void rejectsAbsoluteUrl() {
        // Finding: Absolute URLs could bypass path restrictions
        Optional<String> error = AllowListValidator.validateGh(List.of("api", "https://api.github.com/user"));
        assertThat(error).isPresent();
        assertThat(error.get()).contains("absolute");
    }

    @Test
    void rejectsGlobalFlagsBeforeWriteVerb() {
        // Finding: -R netspringio/netspring pr review bypassed subcommand detection
        Optional<String> error =
                AllowListValidator.validateGh(List.of("-R", "netspringio/netspring", "pr", "review", "1", "--approve"));
        assertThat(error).isPresent();
        assertThat(error.get()).contains("review");
    }

    @Test
    void acceptsGlobalFlagsBeforeReadVerb() {
        // Global flags should be parsed correctly for allowed verbs too
        Optional<String> error =
                AllowListValidator.validateGh(List.of("-R", "netspringio/netspring", "pr", "view", "123"));
        assertThat(error).isEmpty();
    }

    @Test
    void rejectsPrComment() {
        // Additional write verb
        Optional<String> error = AllowListValidator.validateGh(List.of("pr", "comment", "1", "--body", "x"));
        assertThat(error).isPresent();
    }

    @Test
    void rejectsPrEdit() {
        // Additional write verb
        Optional<String> error = AllowListValidator.validateGh(List.of("pr", "edit", "1", "--title", "x"));
        assertThat(error).isPresent();
    }

    @Test
    void rejectsWorkflowRun() {
        // Write operation
        Optional<String> error = AllowListValidator.validateGh(List.of("workflow", "run", "ci"));
        assertThat(error).isPresent();
        assertThat(error.get()).contains("workflow");
    }

    @Test
    void acceptsQueryOnlyGraphql() {
        // Valid query should still be accepted
        String query = "query { viewer { login } }";
        Optional<String> error = AllowListValidator.validateGh(List.of("api", "graphql", "-f", "query=" + query));
        assertThat(error).isEmpty();
    }

    @Test
    void acceptsGetMethod() {
        // Explicit GET should be allowed
        Optional<String> error = AllowListValidator.validateGh(List.of("api", "repos/foo/bar/pulls", "-X", "GET"));
        assertThat(error).isEmpty();
    }

    @Test
    void allowsAtMeOnlyAsSearchQualifierValue() {
        assertThat(AllowListValidator.validateGh(
                        List.of("search", "prs", "--review-requested=@me", "--state=open", "--json", "number")))
                .isEmpty();
        assertThat(AllowListValidator.validateGh(List.of("search", "prs", "--author", "@me", "--json", "number")))
                .isEmpty();
    }

    @Test
    void refusesAtMeWhereGhWouldReadAFile() {
        // -f/-F read @values from disk, so @me there is a file named "me"
        assertThat(AllowListValidator.validateGh(List.of("api", "graphql", "-f", "query=@me")))
                .isPresent();
        assertThat(AllowListValidator.validateGh(List.of("api", "graphql", "-F", "query=@me")))
                .isPresent();
        assertThat(AllowListValidator.validateGh(List.of("api", "repos/a/b/pulls", "--input", "@me")))
                .isPresent();
        assertThat(AllowListValidator.validateGh(List.of("search", "prs", "--title=@me")))
                .isPresent();
    }

    @Test
    void repoAllowsOnlyView() {
        assertThat(AllowListValidator.validateGh(List.of("repo", "view", "netspringio/netspring")))
                .isEmpty();
        for (String verb : List.of("create", "delete", "edit", "fork", "sync", "rename", "archive", "deploy-key")) {
            assertThat(AllowListValidator.validateGh(List.of("repo", verb, "a/b")))
                    .as(verb)
                    .isPresent();
        }
        assertThat(AllowListValidator.validateGh(List.of("-R", "a/b", "repo", "delete")))
                .isPresent();
        assertThat(AllowListValidator.validateGh(List.of("repo"))).isPresent();
    }

    @Test
    void searchAllowsOnlyKnownReadVerbs() {
        assertThat(AllowListValidator.validateGh(List.of("search", "code", "foo")))
                .isEmpty();
        assertThat(AllowListValidator.validateGh(List.of("search", "anything", "foo")))
                .isPresent();
    }

    @Test
    void refusesGraphqlSubscription() {
        assertThat(AllowListValidator.validateGh(
                        List.of("api", "graphql", "-f", "query=subscription{issueCommentAdded{id}}")))
                .isPresent();
    }

    @Test
    void refusesWeb() {
        assertThat(AllowListValidator.validateGh(List.of("pr", "view", "1", "--web")))
                .isPresent();
        assertThat(AllowListValidator.validateGh(List.of("pr", "view", "1", "-w")))
                .isPresent();
    }
}
