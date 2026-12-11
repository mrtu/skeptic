package dev.joao.skeptic.mcp.internal.submit;

import dev.joao.skeptic.core.finding.AnchorInput;
import dev.joao.skeptic.core.finding.FindingSubmission;
import dev.joao.skeptic.core.finding.FlowStep;
import dev.joao.skeptic.core.finding.ReviewScope;
import dev.joao.skeptic.core.finding.SubmissionResult;
import dev.joao.skeptic.core.finding.SubmissionSink;
import dev.joao.skeptic.core.git.DiffSource;
import dev.joao.skeptic.core.git.GitObjects;
import dev.joao.skeptic.core.model.AnchorRole;
import dev.joao.skeptic.core.model.FindingFileId;
import dev.joao.skeptic.core.model.Introduced;
import dev.joao.skeptic.core.model.Severity;
import dev.joao.skeptic.mcp.read.ToolHandler;
import dev.joao.skeptic.mcp.read.ToolResult;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.regex.Pattern;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * {@code submit_finding} (DESIGN §8.2): checks the id, that every anchor exists at its side with the quoted
 * text, that the one primary anchor touches the diff unless the finding is pre-existing, and that flow steps
 * resolve. Only a submission that passes reaches the {@link SubmissionSink}. One job may store at most
 * {@link FindingQuota}'s number of distinct findings (F3-5).
 */
public final class SubmitFindingHandler implements ToolHandler {
    // A line break, as the contract's title pattern refuses: a heading is one line
    private static final Pattern LINE_BREAK = Pattern.compile("\\R");

    private final SubmissionSink sink;
    private final GitObjects git;
    private final DiffSource diffs;
    private final ObjectMapper mapper;
    private final FindingQuota quota;

    public SubmitFindingHandler(
            SubmissionSink sink, GitObjects git, DiffSource diffs, ObjectMapper mapper, FindingQuota quota) {
        this.sink = sink;
        this.git = git;
        this.diffs = diffs;
        this.mapper = mapper;
        this.quota = quota;
    }

    @Override
    public ToolResult execute(ReviewScope scope, JsonNode args) {
        List<String> errors = new ArrayList<>();
        Optional<FindingSubmission> submission;
        try {
            submission = check(scope, args, errors);
        } catch (ScopeFiles.DiffUnavailable e) {
            return Results.unavailable();
        }
        if (submission.isEmpty()) {
            return Results.rejected(mapper, errors);
        }
        FindingFileId id = submission.get().id();
        FindingQuota.Admission admission = quota.admit(scope.job(), id);
        if (admission == FindingQuota.Admission.FULL) {
            return Results.rejected(
                    mapper,
                    List.of("this review already stored " + quota.max() + " findings, the most one review may."
                            + " Resubmit an existing id to change it, or merge related findings"));
        }
        SubmissionResult result = sink.submitFinding(scope, submission.get());
        if (result instanceof SubmissionResult.Rejected && admission == FindingQuota.Admission.NEW) {
            quota.forget(scope.job(), id);
        }
        return Results.submission(mapper, result);
    }

    private Optional<FindingSubmission> check(ReviewScope scope, JsonNode args, List<String> errors) {
        Optional<FindingFileId> id = FindingIds.parse(Args.required(args, "id"), scope, errors);
        Optional<Severity> severity = severity(Args.required(args, "severity"));
        if (severity.isEmpty()) {
            errors.add("severity " + Args.quote(Args.required(args, "severity"))
                    + " is not blocker, warning, suggestion or nit");
        }
        if (id.isPresent()
                && severity.isPresent()
                && id.get().letter() != severity.get()
                && !scope.previousIds().contains(id.get())) {
            errors.add("id " + id.get() + " has letter " + id.get().letter().letter() + ", but severity is "
                    + Args.required(args, "severity") + ". A new finding's letter is its severity: use "
                    + scope.pr() + "-" + severity.get().letter() + "<n>, as in the review file");
        }
        String title = Args.required(args, "title");
        if (title.isBlank()) {
            errors.add("title is blank. Use the finding's title from the review file");
        } else if (LINE_BREAK.matcher(title).find()) {
            // A title is a heading's one line: a line break would let the rest read as the block's next line, a field
            // included, wherever the title is written back (THR review T2-3)
            errors.add("title has a line break. Use the finding's title from the review file, which is one line");
        }
        Optional<Introduced> introduced = introduced(Args.required(args, "introduced"));
        if (introduced.isEmpty()) {
            errors.add("introduced " + Args.quote(Args.required(args, "introduced"))
                    + " is not introduced or pre-existing");
        }

        ScopeFiles files = new ScopeFiles(git, diffs, scope);
        AnchorChecker checker = new AnchorChecker(files);
        JsonNode anchorNodes = args.path("anchors");
        long primaries = 0;
        for (JsonNode node : anchorNodes) {
            if (AnchorChecker.role(Args.required(node, "role")).equals(Optional.of(AnchorRole.PRIMARY))) {
                primaries++;
            }
        }
        if (anchorNodes.size() > 0 && primaries != 1) {
            errors.add("anchors: " + primaries + " are primary, but exactly one must be. Mark the anchor where the"
                    + " problem is as primary and the others as related");
        }
        if (anchorNodes.size() == 0) {
            errors.add("anchors: none given. Give at least the primary anchor");
        }
        List<AnchorInput> anchors = new ArrayList<>();
        int index = 0;
        for (JsonNode node : anchorNodes) {
            index++;
            String label = "anchor " + index;
            Optional<AnchorInput> anchor = checker.anchor(label, node, errors);
            anchor.ifPresent(anchors::add);
            if (anchor.isPresent()
                    && anchor.get().role() == AnchorRole.PRIMARY
                    && introduced.equals(Optional.of(Introduced.INTRODUCED))) {
                checker.requireInDiff(label, anchor.get(), errors);
            }
        }
        List<FlowStep> flow = new ArrayList<>();
        index = 0;
        for (JsonNode node : args.path("flow")) {
            index++;
            checker.flowStep(index, node, errors).ifPresent(flow::add);
        }
        if (!errors.isEmpty() || id.isEmpty() || severity.isEmpty() || introduced.isEmpty()) {
            return Optional.empty();
        }
        return Optional.of(new FindingSubmission(id.get(), severity.get(), title, introduced.get(), anchors, flow));
    }

    static Optional<Severity> severity(String text) {
        return switch (text) {
            case "blocker" -> Optional.of(Severity.BLOCKER);
            case "warning" -> Optional.of(Severity.WARNING);
            case "suggestion" -> Optional.of(Severity.SUGGESTION);
            case "nit" -> Optional.of(Severity.NIT);
            default -> Optional.empty();
        };
    }

    static Optional<Introduced> introduced(String text) {
        return switch (text) {
            case "introduced" -> Optional.of(Introduced.INTRODUCED);
            case "pre-existing" -> Optional.of(Introduced.PRE_EXISTING);
            default -> Optional.empty();
        };
    }
}
