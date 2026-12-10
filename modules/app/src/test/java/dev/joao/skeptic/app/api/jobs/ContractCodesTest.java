package dev.joao.skeptic.app.api.jobs;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/**
 * Wave M3b review, smaller and N21-7: the contract names what the app sends. {@code Problem.code} lists the index
 * codes, {@code Unavailable} declares {@code Retry-After}, an INDEX job's params are {@code {reindex}}, and POST
 * /api/jobs may answer 409.
 */
class ContractCodesTest {
    private final OpenApiContract contract = OpenApiContract.get();

    @Test
    void problemCodeListsTheIndexCodes() {
        String codes = contract.at("/components/schemas/Problem/properties/code/description")
                .asString();

        assertThat(codes).contains("INDEX_BUSY", "INDEX_NOT_PINNED", "INDEX_QUEUE_FULL");
    }

    @Test
    void unavailableDeclaresRetryAfter() {
        assertThat(contract.at("/components/responses/Unavailable/headers/Retry-After")
                        .isMissingNode())
                .isFalse();
    }

    @Test
    void anIndexJobsParamsAreReindexAndItsRefusalsAreDeclared() {
        assertThat(contract.at("/components/schemas/NewJob/properties/params/description")
                        .asString())
                .contains("INDEX: {reindex}")
                .doesNotContain("INDEX: {commit}");
        assertThat(contract.problems(
                        "POST",
                        "/api/jobs",
                        409,
                        "application/problem+json",
                        "{\"status\":409,\"code\":\"INDEX_QUEUE_FULL\",\"detail\":\"full\"}"))
                .isEmpty();
        assertThat(contract.at("/components/schemas/Job/properties/error/description")
                        .asString())
                .contains("INDEX_RUNNING");
    }
}
