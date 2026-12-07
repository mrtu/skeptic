package dev.joao.skeptic.mcp.internal.submit;

import dev.joao.skeptic.core.finding.AnchorInput;
import dev.joao.skeptic.core.finding.HintKind;
import dev.joao.skeptic.core.finding.HintSubmission;
import dev.joao.skeptic.core.finding.ReviewScope;
import dev.joao.skeptic.core.finding.SubmissionResult;
import dev.joao.skeptic.core.finding.SubmissionSink;
import dev.joao.skeptic.core.git.DiffSource;
import dev.joao.skeptic.core.git.GitObjects;
import dev.joao.skeptic.mcp.read.ToolHandler;
import dev.joao.skeptic.mcp.read.ToolResult;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * {@code submit_hint} (DESIGN §8.2): a kind of the five, an optional anchor resolved like a finding's, and
 * text the registry has already limited to 1,000 characters. The text is stored as given. One job may store at
 * most {@link HintQuota}'s number of hints.
 */
public final class SubmitHintHandler implements ToolHandler {
    private final SubmissionSink sink;
    private final GitObjects git;
    private final DiffSource diffs;
    private final ObjectMapper mapper;
    private final HintQuota quota;

    public SubmitHintHandler(
            SubmissionSink sink, GitObjects git, DiffSource diffs, ObjectMapper mapper, HintQuota quota) {
        this.sink = sink;
        this.git = git;
        this.diffs = diffs;
        this.mapper = mapper;
        this.quota = quota;
    }

    @Override
    public ToolResult execute(ReviewScope scope, JsonNode args) {
        List<String> errors = new ArrayList<>();
        Optional<HintKind> kind = kind(Args.required(args, "kind"));
        if (kind.isEmpty()) {
            errors.add("kind " + Args.quote(Args.required(args, "kind"))
                    + " is not intent, risk, question, use-case or test-gap");
        }
        String text = Args.required(args, "text");
        if (text.isBlank()) {
            errors.add("text is blank. Write the hint");
        }
        Optional<AnchorInput> anchor = Optional.empty();
        JsonNode anchorNode = args.path("anchor");
        if (anchorNode.isObject()) {
            try {
                anchor = new AnchorChecker(new ScopeFiles(git, diffs, scope)).anchor("anchor", anchorNode, errors);
            } catch (ScopeFiles.DiffUnavailable e) {
                return Results.unavailable();
            }
        }
        if (!errors.isEmpty() || kind.isEmpty()) {
            return Results.rejected(mapper, errors);
        }
        Optional<String> unit = Args.string(args, "unit");
        if (!quota.take(scope.job())) {
            return Results.rejected(
                    mapper,
                    List.of("this review already stored " + quota.max() + " hints, the most one review may. Keep"
                            + " the hints that matter most in the findings instead"));
        }
        SubmissionResult result = sink.submitHint(scope, new HintSubmission(kind.get(), anchor, unit, text));
        if (result instanceof SubmissionResult.Rejected) {
            quota.giveBack(scope.job());
        }
        return Results.submission(mapper, result);
    }

    static Optional<HintKind> kind(String text) {
        return switch (text) {
            case "intent" -> Optional.of(HintKind.INTENT);
            case "risk" -> Optional.of(HintKind.RISK);
            case "question" -> Optional.of(HintKind.QUESTION);
            case "use-case" -> Optional.of(HintKind.USE_CASE);
            case "test-gap" -> Optional.of(HintKind.TEST_GAP);
            default -> Optional.empty();
        };
    }
}
