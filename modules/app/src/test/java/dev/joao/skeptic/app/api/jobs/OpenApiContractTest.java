package dev.joao.skeptic.app.api.jobs;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/** The validator the API tests rely on rejects what the contract rejects, so a passing API test means something. */
class OpenApiContractTest {

    private static final String VALID_JOB = """
            {"id":"01ARZ3NDEKTSV4RRFFQ69G5FAV","type":"SYNC","status":"QUEUED","priority":"user","attempt":1,
             "createdAt":"2026-12-04T10:00:00Z","pr":5}""";

    private final OpenApiContract contract = OpenApiContract.get();

    @Test
    void acceptsAValidJob() {
        assertThat(contract.validateSchema("Job", VALID_JOB)).isEmpty();
        assertThat(contract.problems("GET", "/api/jobs", 200, "application/json", "[" + VALID_JOB + "]"))
                .isEmpty();
    }

    @Test
    void rejectsJobsThatBreakTheSchema() {
        assertThat(contract.validateSchema("Job", VALID_JOB.replace("\"id\":\"01ARZ3NDEKTSV4RRFFQ69G5FAV\",", "")))
                .as("missing id")
                .isNotEmpty();
        assertThat(contract.validateSchema("Job", VALID_JOB.replace("01ARZ3NDEKTSV4RRFFQ69G5FAV", "nope")))
                .as("not a ULID")
                .isNotEmpty();
        assertThat(contract.validateSchema("Job", VALID_JOB.replace("\"pr\":5", "\"pr\":null")))
                .as("null instead of absent")
                .isNotEmpty();
        assertThat(contract.validateSchema("Job", VALID_JOB.replace("2026-12-04T10:00:00Z", "yesterday")))
                .as("not a date-time")
                .isNotEmpty();
        assertThat(contract.validateSchema("Job", VALID_JOB.replace("\"user\"", "\"USER\"")))
                .as("priority casing")
                .isNotEmpty();
        assertThat(contract.validateSchema("Job", VALID_JOB.replace("QUEUED", "queued")))
                .as("status casing")
                .isNotEmpty();
    }

    @Test
    void rejectsUndeclaredStatusesAndContentTypes() {
        assertThat(contract.problems("GET", "/api/jobs/{id}", 500, "application/json", "{}"))
                .isNotEmpty();
        assertThat(contract.problems("GET", "/api/jobs/{id}", 404, "application/json", "{\"status\":404}"))
                .as("errors are problem+json")
                .isNotEmpty();
        assertThat(contract.problems("GET", "/api/jobs/{id}", 404, "application/problem+json", "{\"status\":404}"))
                .isEmpty();
        assertThat(contract.problems("GET", "/api/nowhere", 200, "application/json", "{}"))
                .isNotEmpty();
    }

    @Test
    void resolvesInlineSchemasUnderTemplatedPaths() {
        assertThat(contract.problems("GET", "/api/prs", 200, "application/json", "[{\"number\":1}]"))
                .as("PrSummary needs title, author and more")
                .isNotEmpty();
        assertThat(contract.problems("GET", "/api/prs/{n}", 200, "application/json", "{\"number\":1}"))
                .isNotEmpty();
    }
}
