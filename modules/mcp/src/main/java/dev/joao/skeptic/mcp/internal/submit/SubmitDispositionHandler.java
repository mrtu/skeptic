package dev.joao.skeptic.mcp.internal.submit;

import dev.joao.skeptic.core.finding.DispositionSubmission;
import dev.joao.skeptic.core.finding.ReviewScope;
import dev.joao.skeptic.core.finding.SubmissionSink;
import dev.joao.skeptic.core.model.Disposition;
import dev.joao.skeptic.core.model.FindingFileId;
import dev.joao.skeptic.mcp.read.ToolHandler;
import dev.joao.skeptic.mcp.read.ToolResult;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.stream.Collectors;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * {@code submit_disposition} (DESIGN §8.2): the id must be a finding of the previous review and the
 * disposition one of the five. The rationale is stored as given.
 */
public final class SubmitDispositionHandler implements ToolHandler {
    /** Most previous ids listed in one message. */
    static final int MAX_LISTED = 30;

    private final SubmissionSink sink;
    private final ObjectMapper mapper;

    public SubmitDispositionHandler(SubmissionSink sink, ObjectMapper mapper) {
        this.sink = sink;
        this.mapper = mapper;
    }

    @Override
    public ToolResult execute(ReviewScope scope, JsonNode args) {
        List<String> errors = new ArrayList<>();
        Optional<FindingFileId> id = FindingIds.parse(Args.required(args, "id"), scope, errors);
        if (id.isPresent() && !scope.previousIds().contains(id.get())) {
            errors.add(
                    scope.previousIds().isEmpty()
                            ? "id " + id.get()
                                    + " is not in the previous review, and this review has no previous review."
                                    + " Dispositions are only for re-reviews: drop this call"
                            : "id " + id.get() + " is not in the previous review. Its findings are: " + listed(scope));
        }
        Optional<Disposition> disposition = disposition(Args.required(args, "disposition"));
        if (disposition.isEmpty()) {
            errors.add("disposition " + Args.quote(Args.required(args, "disposition"))
                    + " is not open, fixed, not-relevant, voided or regressed");
        }
        String rationale = Args.required(args, "rationale");
        if (rationale.isBlank()) {
            errors.add("rationale is blank. Say why, as in the review log");
        }
        if (!errors.isEmpty() || id.isEmpty() || disposition.isEmpty()) {
            return Results.rejected(mapper, errors);
        }
        return Results.submission(
                mapper,
                sink.submitDisposition(scope, new DispositionSubmission(id.get(), disposition.get(), rationale)));
    }

    private static String listed(ReviewScope scope) {
        List<FindingFileId> ids = scope.previousIds().stream().sorted().toList();
        String shown =
                ids.stream().limit(MAX_LISTED).map(FindingFileId::toString).collect(Collectors.joining(", "));
        return ids.size() > MAX_LISTED ? shown + ", ..." : shown;
    }

    static Optional<Disposition> disposition(String text) {
        return switch (text) {
            case "open" -> Optional.of(Disposition.OPEN);
            case "fixed" -> Optional.of(Disposition.FIXED);
            case "not-relevant" -> Optional.of(Disposition.NOT_RELEVANT);
            case "voided" -> Optional.of(Disposition.VOIDED);
            case "regressed" -> Optional.of(Disposition.REGRESSED);
            default -> Optional.empty();
        };
    }
}
