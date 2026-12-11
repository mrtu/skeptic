package dev.joao.skeptic.mcp.internal.submit;

import dev.joao.skeptic.core.finding.ReviewScope;
import dev.joao.skeptic.core.git.DiffSource;
import dev.joao.skeptic.core.git.GitObjects;
import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.model.Side;
import dev.joao.skeptic.core.overlay.OverlayProposal;
import dev.joao.skeptic.core.overlay.ProposalKind;
import dev.joao.skeptic.core.overlay.ProposalSink;
import dev.joao.skeptic.mcp.internal.submit.ScopeFiles.FileText;
import dev.joao.skeptic.mcp.read.ToolHandler;
import dev.joao.skeptic.mcp.read.ToolResult;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Set;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * {@code overlay_finding}, {@code overlay_learn}, {@code overlay_flow} and {@code overlay_flag} (DESIGN §8.2, §10).
 * Checks what can be checked against the review's commits, then hands the tool input, unchanged, to the
 * {@link ProposalSink}, which validates against the overlay commit and stores it. Nothing is applied here.
 */
public final class OverlayProposalHandler implements ToolHandler {
    private final ProposalKind kind;
    private final ProposalSink sink;
    private final GitObjects git;
    private final DiffSource diffs;
    private final ObjectMapper mapper;

    public OverlayProposalHandler(
            ProposalKind kind, ProposalSink sink, GitObjects git, DiffSource diffs, ObjectMapper mapper) {
        this.kind = kind;
        this.sink = sink;
        this.git = git;
        this.diffs = diffs;
        this.mapper = mapper;
    }

    @Override
    public ToolResult execute(ReviewScope scope, JsonNode args) {
        List<String> reasons = new ArrayList<>();
        String module = Args.required(args, "module");
        checkModule(module, reasons);
        try {
            switch (kind) {
                case FINDING -> checkFinding(scope, args, reasons);
                case LEARN -> checkLearn(new ScopeFiles(git, diffs, scope), args, reasons);
                case FLOW -> checkFlow(new ScopeFiles(git, diffs, scope), args, reasons);
                case FLAG -> checkFlag(args, reasons);
            }
        } catch (ScopeFiles.DiffUnavailable e) {
            return Results.unavailable();
        }
        if (!reasons.isEmpty()) {
            return Results.proposalRejected(mapper, reasons);
        }
        OverlayProposal proposal =
                new OverlayProposal(Optional.of(scope.job()), kind, module, mapper.writeValueAsString(args));
        return Results.proposal(mapper, sink.propose(scope, proposal));
    }

    private static void checkModule(String module, List<String> reasons) {
        if (module.isBlank()) {
            reasons.add("module is blank. Give the overlay module that owns the code");
        } else if (module.startsWith("-")
                || module.codePoints().anyMatch(c -> Character.isWhitespace(c) || Character.isISOControl(c))) {
            reasons.add("module " + Args.quote(module) + " is not a module name. Give the overlay module name, e.g."
                    + " as the overlay tool shows it");
        }
    }

    private void checkFinding(ReviewScope scope, JsonNode args, List<String> reasons) {
        if (Args.required(args, "summary").isBlank()) {
            reasons.add("summary is blank. Say what the defect is");
        }
        ScopeFiles files = new ScopeFiles(git, diffs, scope);
        int index = 0;
        for (JsonNode item : args.path("evidence")) {
            index++;
            String label = "evidence " + index;
            String pathText = Args.required(item, "path");
            Args.PathOrError path = Args.path(pathText);
            if (path.error().isPresent()) {
                reasons.add(label + ": path " + Args.quote(pathText) + " is not a repository path ("
                        + path.error().get() + ")");
                continue;
            }
            Side side =
                    AnchorChecker.side(Args.string(item, "side").orElse("BASE")).orElse(Side.BASE);
            Optional<OptionalInt> line = Args.line(item, "line");
            if (line.isEmpty() || line.get().isEmpty()) {
                reasons.add(label + ": line " + Args.raw(item, "line") + " is not a line number. Lines start at 1");
                continue;
            }
            checkLine(label, files, side, path.path().orElseThrow(), line.get().getAsInt(), reasons);
        }
    }

    private static void checkLine(
            String label, ScopeFiles files, Side side, RepoPath path, int line, List<String> reasons) {
        FileText file = files.file(side, path);
        switch (file) {
            case FileText.Missing m ->
                reasons.add(label + ": " + Args.quote(path) + " does not exist at " + side
                        + ". Evidence must cite code that" + " exists at the PR base, which the overlay describes");
            case FileText.Text text -> {
                if (line > text.lines().size()) {
                    reasons.add(label + ": line " + line + " is past the end of " + Args.quote(path) + " at " + side
                            + ", which has " + AnchorChecker.count(text.lines().size()));
                }
            }
            case FileText.Binary b ->
                reasons.add(label + ": " + Args.quote(path) + " at " + side + " is a binary file");
            case FileText.TooLarge t ->
                reasons.add(label + ": " + Args.quote(path) + " at " + side + " is too large to cite (" + t.bytes()
                        + " bytes)");
        }
    }

    /** Adds a reason when the path exists at neither HEAD nor BASE of the review. */
    private static void requireExists(String label, ScopeFiles files, RepoPath path, List<String> reasons) {
        if (files.file(Side.HEAD, path) instanceof FileText.Missing
                && files.file(Side.BASE, path) instanceof FileText.Missing) {
            reasons.add(label + ": " + Args.quote(path) + " exists at neither HEAD nor BASE. Check the path with the"
                    + " source or grep tool");
        }
    }

    private static void checkLearn(ScopeFiles files, JsonNode args, List<String> reasons) {
        if (Args.required(args, "question").isBlank()) {
            reasons.add("question is blank. Give the question the files answer");
        }
        Set<String> seen = new HashSet<>();
        int index = 0;
        for (JsonNode file : args.path("files")) {
            index++;
            String text = file.isString() ? file.stringValue() : "";
            Args.PathOrError path = Args.path(text);
            path.error()
                    .ifPresent(problem ->
                            reasons.add("files: " + Args.quote(text) + " is not a repository path (" + problem + ")"));
            if (!seen.add(text)) {
                reasons.add("files: entry " + index + " repeats " + Args.quote(text) + ". List each file once");
            } else if (path.path().isPresent()) {
                requireExists("files: entry " + index, files, path.path().get(), reasons);
            }
        }
    }

    /**
     * A version 1 flow (overlay format P4): a name, an entry point and steps by symbol id, each with its edge. Ids are
     * checked for form here: the store resolves them and confirms every edge in the index at the overlay commit. A
     * step naming its file is checked against the review's commits, with or without a repository path's leading
     * {@code /}.
     */
    private static void checkFlow(ScopeFiles files, JsonNode args, List<String> reasons) {
        if (Args.required(args, "name").isBlank()) {
            reasons.add("name is blank. Say what the flow does, e.g. Save an experiment");
        }
        checkSymbol("entry: id", Args.required(args.path("entry"), "id"), reasons);
        int index = 0;
        for (JsonNode step : args.path("steps")) {
            index++;
            checkStep(files, "step " + index, step, reasons);
        }
    }

    private static void checkStep(ScopeFiles files, String label, JsonNode step, List<String> reasons) {
        checkSymbol(label + ": id", Args.required(step, "id"), reasons);
        Optional<String> via = Args.string(step, "via");
        via.ifPresent(v -> checkSymbol(label + ": via", v, reasons));
        boolean viaEdge = Args.required(step, "edge").equals("via");
        if (viaEdge && via.isEmpty()) {
            reasons.add(label + ": a via edge names its wrapper in via");
        } else if (!viaEdge && via.isPresent()) {
            reasons.add(label + ": via is only for a via edge");
        }
        Optional<OptionalInt> line = Args.line(step, "line");
        Optional<OptionalInt> endLine = Args.line(step, "endLine");
        if (endLine.isPresent() && line.isEmpty()) {
            reasons.add(label + ": endLine needs line");
        } else if (line.isPresent() && endLine.isPresent()) {
            OptionalInt start = line.get();
            OptionalInt end = endLine.get();
            if (start.isPresent() && end.isPresent() && end.getAsInt() < start.getAsInt()) {
                reasons.add(label + ": endLine " + end.getAsInt() + " is before line " + start.getAsInt());
            }
        }
        Optional<String> file = Args.string(step, "file");
        if (file.isPresent()) {
            String text = file.get().startsWith("/") ? file.get().substring(1) : file.get();
            Args.PathOrError path = Args.path(text);
            path.error()
                    .ifPresent(problem -> reasons.add(label + ": file " + Args.quote(file.get())
                            + " is not a repository path (" + problem + ")"));
            path.path().ifPresent(p -> requireExists(label, files, p, reasons));
        }
    }

    private static void checkSymbol(String label, String text, List<String> reasons) {
        if (Args.symbol(text).isEmpty()) {
            reasons.add(label + " " + Args.quote(text) + " is not a symbol id. Use fqn or fqn#method(paramErasures),"
                    + " e.g. io.netspring.Foo#bar(java.lang.String,int)");
        }
    }

    private static void checkFlag(JsonNode args, List<String> reasons) {
        String symbol = Args.required(args, "symbol");
        if (Args.symbol(symbol).isEmpty()) {
            reasons.add("symbol " + Args.quote(symbol) + " is not a symbol id. Use fqn or fqn#method(paramErasures),"
                    + " e.g. io.netspring.Foo#bar(java.lang.String,int)");
        }
        if (Args.required(args, "note").isBlank()) {
            reasons.add("note is blank. Say what the code actually does, with file:line evidence");
        }
    }
}
