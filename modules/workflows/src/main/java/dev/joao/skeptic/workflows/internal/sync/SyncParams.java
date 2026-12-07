package dev.joao.skeptic.workflows.internal.sync;

import dev.joao.skeptic.core.InfrastructureException;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.PrNumber;
import java.util.List;
import java.util.Optional;
import org.jspecify.annotations.Nullable;
import tools.jackson.databind.ObjectMapper;

/**
 * Parameters for a sync job, and the {@code refs} stage's payload.
 *
 * @param pr PR number
 * @param head head SHA (present after fetch)
 * @param baseTip base branch tip SHA (present after fetch)
 * @param baseRef base branch name
 * @param stackParents PRs this one is stacked on
 * @param previousReview the previous review's {@code Base SHA} and {@code Reviewed at head}, the arguments of the
 *     agent's {@code rebase_check.sh}: given as job params ({@code oldBase}, {@code oldHead}) or read from the review
 *     file by the {@code refs} stage
 */
public record SyncParams(
        PrNumber pr,
        @Nullable CommitSha head,
        @Nullable CommitSha baseTip,
        String baseRef,
        List<PrNumber> stackParents,
        Optional<PreviousReview> previousReview) {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    /** The provenance rows of the previous review. */
    public record PreviousReview(CommitSha baseSha, CommitSha head) {}

    public SyncParams {
        stackParents = List.copyOf(stackParents);
    }

    public SyncParams(
            PrNumber pr,
            @Nullable CommitSha head,
            @Nullable CommitSha baseTip,
            String baseRef,
            List<PrNumber> stackParents) {
        this(pr, head, baseTip, baseRef, stackParents, Optional.empty());
    }

    public SyncParams withPins(CommitSha pinnedHead, CommitSha pinnedBaseTip, Optional<PreviousReview> previous) {
        return new SyncParams(pr, pinnedHead, pinnedBaseTip, baseRef, stackParents, previous);
    }

    public static SyncParams parse(String json) {
        try {
            Dto dto = MAPPER.readValue(json, Dto.class);
            Optional<PreviousReview> previous = dto.oldBase != null && dto.oldHead != null
                    ? Optional.of(new PreviousReview(CommitSha.of(dto.oldBase), CommitSha.of(dto.oldHead)))
                    : Optional.empty();
            return new SyncParams(
                    PrNumber.of(dto.pr),
                    dto.head != null ? CommitSha.of(dto.head) : null,
                    dto.baseTip != null ? CommitSha.of(dto.baseTip) : null,
                    dto.baseRef,
                    dto.stackParents == null
                            ? List.of()
                            : dto.stackParents.stream().map(PrNumber::of).toList(),
                    previous);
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
                    params.stackParents.stream().map(PrNumber::value).toList(),
                    params.previousReview.map(p -> p.baseSha().hex()).orElse(null),
                    params.previousReview.map(p -> p.head().hex()).orElse(null));
            return MAPPER.writeValueAsString(dto);
        } catch (Exception e) {
            throw new InfrastructureException("failed to serialise SyncParams", e);
        }
    }

    private record Dto(
            int pr,
            @Nullable String head,
            @Nullable String baseTip,
            String baseRef,
            @Nullable List<Integer> stackParents,
            @Nullable String oldBase,
            @Nullable String oldHead) {}
}
