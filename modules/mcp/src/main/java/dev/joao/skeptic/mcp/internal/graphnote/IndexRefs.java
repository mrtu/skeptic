package dev.joao.skeptic.mcp.internal.graphnote;

import dev.joao.skeptic.core.code.CallSite;
import dev.joao.skeptic.core.code.CodeFacts;
import dev.joao.skeptic.core.code.CodeIntel;
import dev.joao.skeptic.core.code.Confidence;
import dev.joao.skeptic.core.code.IndexStatus;
import dev.joao.skeptic.core.code.ReferenceFact;
import dev.joao.skeptic.core.code.ReferenceKind;
import dev.joao.skeptic.core.code.SymbolFact;
import dev.joao.skeptic.core.git.GitObjects;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.LineRange;
import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.model.Side;
import dev.joao.skeptic.core.model.SymbolId;
import dev.joao.skeptic.mcp.internal.read.Blobs;
import dev.joao.skeptic.mcp.internal.read.PathValidator;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.List;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Set;
import tools.jackson.databind.ObjectMapper;

/**
 * Checks what an agent names against the code index and the files at a commit the scope pinned (REF-4): a symbol, a
 * call between two symbols, lines of a file. Shared by {@code submit_graph_note} and {@code submit_explanation}'s
 * edges and refs. Every answer is either what the index has, built from its own rows, or Skeptic's reason in words the
 * agent can act on, with the agent's text JSON-quoted and cut. Nothing here takes a commit from the agent.
 */
public final class IndexRefs {

    /** The edges a note may sit on: calls of every kind and method references. Fields, types and nesting are not. */
    static final Set<ReferenceKind> CALLS = EnumSet.of(
            ReferenceKind.CALL, ReferenceKind.SUPER_CALL, ReferenceKind.CONSTRUCTOR_CALL, ReferenceKind.METHOD_REF);

    /** The most code points of the agent's text quoted in a message. */
    static final int SNIPPET = 120;

    /** The most lines a cited range spans, as a {@code CodeRef}. */
    public static final int SPAN_MAX = 5_000;

    private static final ObjectMapper JSON = new ObjectMapper();

    private IndexRefs() {}

    /** A value the index has, or why not. */
    public sealed interface Checked<T> {
        record Found<T>(T value) implements Checked<T> {}

        record Refused<T>(String why) implements Checked<T> {}
    }

    /**
     * A call the index has from {@code caller} to {@code callee}.
     *
     * @param site the caller's file and the call's line
     */
    public record Call(
            SymbolFact caller, SymbolId callee, ReferenceKind kind, Confidence confidence, RepoPath path, int site) {}

    /** The side's label in a message, such as {@code HEAD commit 96c6d84}. */
    static String label(Side side, CommitSha commit) {
        return side + " commit " + commit.shortHex();
    }

    /** Why the commit's index can't be asked, empty when it is ready. */
    public static Optional<String> notReady(CodeFacts facts, Side side, CommitSha commit) {
        Optional<IndexStatus> status = facts.status(commit);
        String where = "the " + label(side, commit);
        if (status.isEmpty()) {
            return Optional.of(
                    where + " has not been indexed, so nothing can be checked against it. Nothing was stored");
        }
        return switch (status.get().state()) {
            case READY -> Optional.empty();
            case INDEXING ->
                Optional.of(where + " is still being indexed, so nothing can be checked yet. Try again later");
            case FAILED -> Optional.of("indexing " + where + " failed, so nothing can be checked against it");
        };
    }

    /** The declaration of {@code id} at the commit. */
    public static Checked<SymbolFact> symbol(CodeFacts facts, Side side, CommitSha commit, String field, String id) {
        Optional<SymbolId> parsed = parse(id);
        if (parsed.isEmpty()) {
            return new Checked.Refused<>(field + " " + quote(id) + " is not a symbol id. Give an id such as"
                    + " io.x.Foo#bar(java.lang.String), as the symbol tool shows it");
        }
        Optional<SymbolFact> fact = facts.symbol(commit, parsed.get());
        if (fact.isEmpty()) {
            return new Checked.Refused<>("no symbol " + quote(id) + " is declared at the " + label(side, commit)
                    + ". Find its id with the symbol tool");
        }
        return new Checked.Found<>(fact.get());
    }

    /**
     * The call from {@code caller} to {@code callee} at the commit: a call, dispatch or method reference the index
     * has, at any confidence. With a line, it must fall inside the caller's declaration, and the call at that line is
     * taken when the index has one there. Without, the first call site.
     */
    public static Checked<Call> call(
            CodeIntel intel,
            CodeFacts facts,
            Side side,
            CommitSha commit,
            String caller,
            String callee,
            OptionalInt line) {
        Checked<SymbolFact> from = symbol(facts, side, commit, "caller", caller);
        if (from instanceof Checked.Refused<SymbolFact> r) {
            return new Checked.Refused<>(r.why());
        }
        SymbolFact fact = ((Checked.Found<SymbolFact>) from).value();
        Optional<SymbolId> to = parse(callee);
        if (to.isEmpty()) {
            return new Checked.Refused<>(
                    "callee " + quote(callee) + " is not a symbol id. Give it as the callees" + " tool shows it");
        }
        LineRange span = fact.location().lines();
        if (line.isPresent() && !span.contains(line.getAsInt())) {
            return new Checked.Refused<>("line " + line.getAsInt() + " is outside " + quote(caller) + ", which spans"
                    + " lines " + span.start() + "-" + span.end() + " of "
                    + quote(fact.location().path().value())
                    + ". Give the line of the call, or leave it out");
        }
        List<Call> found = new ArrayList<>();
        for (CallSite site : intel.searchCallees(commit, fact.id()).sites()) {
            if (site.callee().equals(to.get())
                    || site.via().map(to.get()::equals).orElse(false)) {
                found.add(new Call(fact, to.get(), site.kind(), site.confidence(), site.path(), site.line()));
            }
        }
        for (ReferenceFact ref : facts.referencesFrom(commit, fact.id())) {
            if (ref.target().equals(to.get()) && CALLS.contains(ref.kind())) {
                found.add(new Call(fact, to.get(), ref.kind(), ref.confidence(), ref.path(), ref.line()));
            }
        }
        if (found.isEmpty()) {
            return new Checked.Refused<>("the index has no call from " + quote(caller) + " to " + quote(callee)
                    + " at the " + label(side, commit) + ". Check the callee with the callees tool");
        }
        Comparator<Call> best =
                Comparator.comparingInt((Call c) -> rank(c.confidence())).thenComparingInt(Call::site);
        if (line.isPresent()) {
            int at = line.getAsInt();
            Call chosen = found.stream().filter(c -> c.site() == at).min(best).orElseGet(() -> {
                Call any = found.stream().min(best).orElseThrow();
                return new Call(
                        fact,
                        any.callee(),
                        any.kind(),
                        any.confidence(),
                        fact.location().path(),
                        at);
            });
            return new Checked.Found<>(chosen);
        }
        Call first = found.stream()
                .min(Comparator.comparingInt(Call::site).thenComparingInt(c -> rank(c.confidence())))
                .orElseThrow();
        return new Checked.Found<>(first);
    }

    /** Lines {@code start} to {@code end} of a text file at the commit: the path in the tree, the lines in the file. */
    public static Checked<LineRange> lines(
            GitObjects git, Side side, CommitSha commit, String path, int start, int end) {
        if (PathValidator.validatePath(path).isPresent()) {
            return new Checked.Refused<>("path " + quote(path) + " is not a repository path. Give it from the"
                    + " repository root, as the source tool takes it");
        }
        RepoPath repoPath;
        try {
            repoPath = RepoPath.of(path);
        } catch (IllegalArgumentException e) {
            return new Checked.Refused<>("path " + quote(path) + " is not a repository path");
        }
        if (end < start || end - start + 1 > SPAN_MAX) {
            return new Checked.Refused<>("lines " + start + "-" + end + " of " + quote(path) + " are not a range of"
                    + " at most " + SPAN_MAX + " lines");
        }
        Blobs.Blob blob = Blobs.read(git, commit, repoPath, Blobs.MAX_BYTES);
        if (blob instanceof Blobs.Blob.Missing) {
            return new Checked.Refused<>(quote(path) + " is not a file at the " + label(side, commit));
        }
        if (blob instanceof Blobs.Blob.TooLarge) {
            return new Checked.Refused<>(
                    quote(path) + " is over 2 MiB at the " + label(side, commit) + ", so its lines can't be cited");
        }
        String text = new String(((Blobs.Blob.Content) blob).bytes(), StandardCharsets.UTF_8);
        int count = lineCount(text);
        if (end > count) {
            return new Checked.Refused<>(
                    quote(path) + " has " + count + " lines at the " + label(side, commit) + ", not " + end);
        }
        return new Checked.Found<>(LineRange.of(start, end));
    }

    /** Lines in a file's text: a final newline ends the last line. */
    static int lineCount(String text) {
        if (text.isEmpty()) {
            return 0;
        }
        int lines = 0;
        for (int i = 0; i < text.length(); i++) {
            if (text.charAt(i) == '\n') {
                lines++;
            }
        }
        return text.endsWith("\n") ? lines : lines + 1;
    }

    /** How sure an edge is, most sure first. */
    static int rank(Confidence confidence) {
        return switch (confidence) {
            case RESOLVED -> 0;
            case DISPATCH -> 1;
            case NAME -> 2;
        };
    }

    private static Optional<SymbolId> parse(String id) {
        if (id.isBlank() || id.length() > dev.joao.skeptic.core.model.CodeRef.SYMBOL_MAX) {
            return Optional.empty();
        }
        try {
            return Optional.of(SymbolId.of(id));
        } catch (IllegalArgumentException e) {
            return Optional.empty();
        }
    }

    /** The agent's text as a JSON string literal, cut, so it can't pass for Skeptic's words. */
    public static String quote(String text) {
        String cut = text.codePointCount(0, text.length()) <= SNIPPET
                ? text
                : text.substring(0, text.offsetByCodePoints(0, SNIPPET - 1)) + "…";
        return JSON.writeValueAsString(cut);
    }
}
