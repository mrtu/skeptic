package dev.joao.skeptic.workflows.internal.sync;

import dev.joao.skeptic.core.InfrastructureException;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.PrNumber;
import java.util.List;
import org.jspecify.annotations.Nullable;
import tools.jackson.databind.ObjectMapper;

/**
 * Parameters for a sync job.
 *
 * @param pr PR number
 * @param head head SHA (present after fetch)
 * @param baseTip base branch tip SHA (present after fetch)
 * @param baseRef base branch name
 * @param stackParents PRs this one is stacked on
 */
public record SyncParams(
        PrNumber pr,
        @Nullable CommitSha head,
        @Nullable CommitSha baseTip,
        String baseRef,
        List<PrNumber> stackParents) {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    public SyncParams {
        stackParents = List.copyOf(stackParents);
    }

    public static SyncParams parse(String json) {
        try {
            Dto dto = MAPPER.readValue(json, Dto.class);
            return new SyncParams(
                    PrNumber.of(dto.pr),
                    dto.head != null ? CommitSha.of(dto.head) : null,
                    dto.baseTip != null ? CommitSha.of(dto.baseTip) : null,
                    dto.baseRef,
                    dto.stackParents.stream().map(PrNumber::of).toList());
        } catch (Exception e) {
            throw new InfrastructureException("failed to parse SyncParams", e);
        }
    }

    public static String serialise(SyncParams params) {
        try {
            Dto dto = new Dto(
                    params.pr.value(),
                    params.head != null ? params.head.hex() : null,
                    params.baseTip != null ? params.baseTip.hex() : null,
                    params.baseRef,
                    params.stackParents.stream().map(PrNumber::value).toList());
            return MAPPER.writeValueAsString(dto);
        } catch (Exception e) {
            throw new InfrastructureException("failed to serialise SyncParams", e);
        }
    }

    private record Dto(
            int pr, @Nullable String head, @Nullable String baseTip, String baseRef, List<Integer> stackParents) {}
}
