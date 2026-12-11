package dev.joao.skeptic.mcp.internal.submit;

import dev.joao.skeptic.core.finding.AnchorInput;
import dev.joao.skeptic.core.finding.FlowStep;
import dev.joao.skeptic.core.git.DiffLine;
import dev.joao.skeptic.core.git.FileDiff;
import dev.joao.skeptic.core.model.AnchorRole;
import dev.joao.skeptic.core.model.LineRange;
import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.model.Side;
import dev.joao.skeptic.core.model.SymbolId;
import dev.joao.skeptic.mcp.internal.submit.ScopeFiles.FileText;
import java.util.ArrayList;
import java.util.List;
import java.util.NavigableSet;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.TreeSet;
import java.util.stream.Collectors;
import tools.jackson.databind.JsonNode;

/**
 * Resolves anchors and flow steps against the review's commits (DESIGN §8.2). Every problem becomes a
 * message that names the anchor or step, says what the file holds and how to fix the submission.
 */
final class AnchorChecker {
    /** Most changed-line ranges listed in one message. */
    static final int MAX_RANGES = 10;

    private final ScopeFiles files;

    AnchorChecker(ScopeFiles files) {
        this.files = files;
    }

    /**
     * Parses and resolves one anchor object.
     *
     * @param label how messages name the anchor, e.g. {@code anchor 2}
     * @return the anchor when it resolves, otherwise empty with the reasons added to {@code errors}
     */
    Optional<AnchorInput> anchor(String label, JsonNode node, List<String> errors) {
        return anchor(label, node, Optional.empty(), errors);
    }

    /**
     * Parses and resolves one anchor object whose role is not an argument but given by the tool: a proposal's
     * evidence is {@code RELATED} and its new anchor {@code PRIMARY} (THR §2.3). Side, path, lines and quoted text
     * are checked exactly as for {@code submit_finding}.
     */
    Optional<AnchorInput> anchor(String label, JsonNode node, AnchorRole role, List<String> errors) {
        return anchor(label, node, Optional.of(role), errors);
    }

    private Optional<AnchorInput> anchor(
            String label, JsonNode node, Optional<AnchorRole> fixedRole, List<String> errors) {
        int before = errors.size();
        Optional<Side> side = side(Args.required(node, "side"));
        if (side.isEmpty()) {
            errors.add(label + ": side " + Args.quote(Args.required(node, "side")) + " is not BASE or HEAD");
        }
        Args.PathOrError path = Args.path(Args.required(node, "path"));
        path.error()
                .ifPresent(problem -> errors.add(label + ": path " + Args.quote(Args.required(node, "path"))
                        + " is not a repository path (" + problem + "). Use the path from the repository root, as git"
                        + " prints it, e.g. src/main/java/Foo.java"));
        OptionalInt start = lineArg(label, node, "start", errors);
        OptionalInt end = lineArg(label, node, "end", errors);
        Optional<AnchorRole> role = fixedRole.isPresent() ? fixedRole : role(Args.required(node, "role"));
        if (role.isEmpty()) {
            errors.add(label + ": role " + Args.quote(Args.required(node, "role")) + " is not primary or related");
        }
        if (start.isPresent() && end.isPresent() && start.getAsInt() > end.getAsInt()) {
            errors.add(label + ": start " + start.getAsInt() + " is after end " + end.getAsInt()
                    + ". Give the first line as start and the last line as end");
        }
        if (errors.size() > before
                || side.isEmpty()
                || path.path().isEmpty()
                || start.isEmpty()
                || end.isEmpty()
                || role.isEmpty()) {
            return Optional.empty();
        }
        LineRange lines = LineRange.of(start.getAsInt(), end.getAsInt());
        String quoted = Args.required(node, "quoted");
        if (!matches(label, side.get(), path.path().get(), lines, quoted, errors)) {
            return Optional.empty();
        }
        return Optional.of(new AnchorInput(side.get(), path.path().get(), lines, quoted, role.get()));
    }

    private boolean matches(
            String label, Side side, RepoPath path, LineRange lines, String quoted, List<String> errors) {
        FileText file = files.file(side, path);
        switch (file) {
            case FileText.Missing m -> {
                Side other = side == Side.HEAD ? Side.BASE : Side.HEAD;
                boolean atOther = !(files.file(other, path) instanceof FileText.Missing);
                errors.add(label + ": " + Args.quote(path) + " does not exist at " + side + "."
                        + (atOther
                                ? " It exists at " + other + ": set side to " + other
                                : " Check the path with the source or grep tool"));
                return false;
            }
            case FileText.TooLarge t -> {
                errors.add(label + ": " + Args.quote(path) + " at " + side + " is " + t.bytes() + " bytes, over the "
                        + ScopeFiles.MAX_BLOB_BYTES + " byte limit for anchors. Anchor a smaller file");
                return false;
            }
            case FileText.Binary b -> {
                errors.add(label + ": " + Args.quote(path) + " at " + side
                        + " is a binary file. Anchor lines of a text file");
                return false;
            }
            case FileText.Text text -> {
                if (lines.end() > text.lines().size()) {
                    errors.add(label + ": " + describe(lines) + " of " + Args.quote(path) + " at " + side + " "
                            + (lines.length() == 1 ? "is" : "are") + " past the end of the file, which has "
                            + AnchorChecker.count(text.lines().size()));
                    return false;
                }
                String actual = String.join("\n", text.lines().subList(lines.start() - 1, lines.end()));
                if (!actual.equals(quoted)) {
                    String hint = actual.replace("\r", "").equals(quoted)
                            ? ". The file has CRLF line endings: keep the \\r at the end of each quoted line"
                            : ". Quote the exact lines, joined with \\n, or fix start and end";
                    errors.add(label + ": " + describe(lines) + " of " + Args.quote(path) + " at " + side + " "
                            + (lines.length() == 1 ? "reads " : "read ") + Args.quote(actual) + ", not "
                            + Args.quote(quoted) + hint);
                    return false;
                }
                return true;
            }
        }
    }

    /**
     * Adds an error when a primary anchor touches no added or removed line of the PR diff at its side.
     * Context lines do not count: they are shown but not changed.
     */
    void requireInDiff(String label, AnchorInput anchor, List<String> errors) {
        Optional<FileDiff> fileDiff = files.diff().file(anchor.path());
        String fix = ". Anchor the primary on a changed line, or set introduced to pre-existing";
        if (fileDiff.isEmpty()) {
            errors.add(label + " is the primary anchor, but " + Args.quote(anchor.path()) + " is not changed by this PR"
                    + fix);
            return;
        }
        NavigableSet<Integer> changed = new TreeSet<>();
        for (var hunk : fileDiff.get().hunks()) {
            for (DiffLine line : hunk.lines()) {
                OptionalInt n = anchor.side() == Side.HEAD
                        ? (line.kind() == DiffLine.Kind.ADDED ? line.headLine() : OptionalInt.empty())
                        : (line.kind() == DiffLine.Kind.REMOVED ? line.baseLine() : OptionalInt.empty());
                n.ifPresent(changed::add);
            }
        }
        if (changed.stream().anyMatch(anchor.lines()::contains)) {
            return;
        }
        Side other = anchor.side() == Side.HEAD ? Side.BASE : Side.HEAD;
        String where = changed.isEmpty()
                ? " No line of " + Args.quote(anchor.path()) + " changes at " + anchor.side() + ", try side " + other
                : " Changed lines at " + anchor.side() + ": " + ranges(changed);
        errors.add(label + " is the primary anchor, but " + describe(anchor.lines()) + " of "
                + Args.quote(anchor.path()) + " at "
                + anchor.side() + " " + (anchor.lines().length() == 1 ? "is" : "are")
                + " not changed by this PR." + where + fix);
    }

    /** Parses and resolves one flow step. The file is looked up at HEAD, then at BASE. */
    Optional<FlowStep> flowStep(int index, JsonNode node, List<String> errors) {
        String label = "flow step " + index;
        int before = errors.size();
        Optional<String> symbolText = Args.string(node, "symbol");
        Optional<String> pathText = Args.string(node, "path");
        Optional<OptionalInt> line = Args.line(node, "line");
        String note = Args.required(node, "note");

        Optional<SymbolId> symbol = Optional.empty();
        if (symbolText.isPresent()) {
            symbol = Args.symbol(symbolText.get());
            if (symbol.isEmpty()) {
                errors.add(label + ": symbol " + Args.quote(symbolText.get()) + " is not a symbol id. Use fqn or"
                        + " fqn#method(paramErasures), e.g. io.netspring.Foo#bar(java.lang.String,int)");
            }
        }
        if (symbolText.isEmpty() && pathText.isEmpty()) {
            errors.add(label + " names neither a path nor a symbol. Give the file path, the symbol id or both");
        }
        if (line.isPresent() && line.get().isEmpty()) {
            errors.add(label + ": line " + Args.raw(node, "line") + " is not a line number. Lines start at 1");
        }
        if (line.isPresent() && pathText.isEmpty()) {
            errors.add(label + " has a line but no path. Give the path the line belongs to");
        }
        Optional<RepoPath> path = Optional.empty();
        if (pathText.isPresent()) {
            Args.PathOrError parsed = Args.path(pathText.get());
            path = parsed.path();
            parsed.error()
                    .ifPresent(problem -> errors.add(label + ": path " + Args.quote(pathText.get())
                            + " is not a repository path (" + problem + ")"));
        }
        OptionalInt lineNumber = line.orElse(OptionalInt.empty());
        if (path.isPresent() && errors.size() == before) {
            resolveStep(label, path.get(), lineNumber, errors);
        }
        if (errors.size() > before) {
            return Optional.empty();
        }
        return Optional.of(new FlowStep(symbol, path, lineNumber, note, false));
    }

    private void resolveStep(String label, RepoPath path, OptionalInt line, List<String> errors) {
        Side side = Side.HEAD;
        FileText file = files.file(Side.HEAD, path);
        if (file instanceof FileText.Missing) {
            side = Side.BASE;
            file = files.file(Side.BASE, path);
        }
        if (file instanceof FileText.Missing) {
            errors.add(label + ": " + Args.quote(path)
                    + " exists at neither HEAD nor BASE. Check the path with the source or" + " grep tool");
            return;
        }
        if (line.isEmpty()) {
            return;
        }
        if (file instanceof FileText.Text text) {
            if (line.getAsInt() > text.lines().size()) {
                errors.add(label + ": line " + line.getAsInt() + " is past the end of " + Args.quote(path) + " at "
                        + side + ", which has "
                        + AnchorChecker.count(text.lines().size()));
            }
        } else {
            errors.add(label + ": " + Args.quote(path) + " at " + side
                    + " is binary or too large to cite a line in. Drop" + " the line or cite a text file");
        }
    }

    private OptionalInt lineArg(String label, JsonNode node, String field, List<String> errors) {
        Optional<OptionalInt> value = Args.line(node, field);
        if (value.isEmpty()) {
            errors.add(label + ": " + field + " is missing");
            return OptionalInt.empty();
        }
        if (value.get().isEmpty()) {
            errors.add(label + ": " + field + " " + Args.raw(node, field) + " is not a line number. Lines start at 1");
        }
        return value.get();
    }

    static Optional<Side> side(String text) {
        return switch (text) {
            case "BASE" -> Optional.of(Side.BASE);
            case "HEAD" -> Optional.of(Side.HEAD);
            default -> Optional.empty();
        };
    }

    static Optional<AnchorRole> role(String text) {
        return switch (text) {
            case "primary" -> Optional.of(AnchorRole.PRIMARY);
            case "related" -> Optional.of(AnchorRole.RELATED);
            default -> Optional.empty();
        };
    }

    /** {@code line 3} or {@code lines 3-5}. */
    static String describe(LineRange lines) {
        return (lines.length() == 1 ? "line " : "lines ") + lines;
    }

    /** {@code 1 line} or {@code 7 lines}. */
    static String count(int lines) {
        return lines + (lines == 1 ? " line" : " lines");
    }

    /** {@code 3, 10-12}, at most {@link #MAX_RANGES} ranges. */
    static String ranges(NavigableSet<Integer> lines) {
        List<LineRange> runs = new ArrayList<>();
        for (int n : lines) {
            int last = runs.size() - 1;
            if (last >= 0 && runs.get(last).end() + 1 == n) {
                runs.set(last, LineRange.of(runs.get(last).start(), n));
            } else {
                runs.add(LineRange.line(n));
            }
        }
        String shown = runs.stream().limit(MAX_RANGES).map(LineRange::toString).collect(Collectors.joining(", "));
        return runs.size() > MAX_RANGES ? shown + ", ..." : shown;
    }
}
