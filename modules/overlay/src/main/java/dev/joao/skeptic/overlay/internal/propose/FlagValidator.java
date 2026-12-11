package dev.joao.skeptic.overlay.internal.propose;

import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.LineRange;
import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.model.SymbolId;
import dev.joao.skeptic.overlay.read.JoinKind;
import dev.joao.skeptic.overlay.read.ModuleOverlay;
import dev.joao.skeptic.overlay.read.OverlayFlag;
import dev.joao.skeptic.overlay.read.SymbolOverlay;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * A flag proposal (DESIGN §10): the note's {@code file:line} evidence is valid at the overlay commit and in the
 * module, the symbol id resolves through the index to exactly one overlay entry of the module, whose {@code name} is
 * what {@code overlay flag} takes. The entry's contract and the cited lines are kept for the user. A flag the entry
 * already has is a conflict.
 */
final class FlagValidator {
    static final Set<String> KEYS = Set.of("module", "symbol", "note");
    private static final Pattern EVIDENCE = Pattern.compile("(/?[^\\s:]+):(\\d{1,7})(?:-(\\d{1,7}))?");
    private static final String TRIM = "()[]{}<>\"'`.,;:!?";
    private static final int SHOWN_CHARS = 500;

    private FlagValidator() {}

    /** A {@code file:line} or {@code file:a-b} token of a note. */
    record Token(String path, LineRange lines) {}

    static void validate(Check check, JsonNode payload) {
        Fields f = check.fields;
        f.onlyKeys(payload, "the flag", KEYS);
        Optional<SymbolId> symbol =
                f.symbol(payload, "symbol", "symbol", check.sources.limits().identifier(), true);
        Optional<String> note =
                f.text(payload, "note", "note", check.sources.limits().flagNote(), true);
        if (note.isEmpty()) {
            return;
        }
        Optional<Token> token = evidence(note.get());
        if (token.isEmpty()) {
            check.problems.add("note cites no file:line evidence. Add the file and line that show what the code does,"
                    + " e.g. src/Foo.java:42");
            return;
        }
        if (check.overlay().isEmpty()) {
            return;
        }
        CommitSha overlay = check.overlay().get();
        Optional<RepoPath> path = resolve(check, token.get().path(), overlay);
        if (path.isEmpty()) {
            check.problems.add("note: evidence " + Fields.quote(token.get().path()) + " does not exist at the overlay"
                    + " commit " + overlay.shortHex() + ", as a repository path or within the module's scope");
            return;
        }
        if (!FindingValidator.inModule(check, "note: evidence", path.get())) {
            return;
        }
        LineRange lines = token.get().lines();
        if (!Cited.within(check, "note: evidence", path.get(), lines, overlay, "the overlay commit")) {
            return;
        }
        String evidence = "/" + path.get().value() + ":" + lines;
        check.shown.put("evidence", evidence);
        check.shown.put("evidenceText", cut(text(check, overlay, path.get(), lines)));
        if (symbol.isEmpty() || !check.indexed("the symbol to overlay entry check")) {
            return;
        }
        Optional<String> entry = entry(check, overlay, symbol.get(), note.get());
        if (entry.isPresent() && check.problems.isEmpty()) {
            ObjectNode out = Json.MAPPER.createObjectNode();
            out.put("module", check.module);
            out.put("entry", entry.get());
            out.put("symbol", symbol.get().value());
            out.put("note", note.get());
            out.put("evidence", evidence);
            check.normalized = Optional.of(Json.MAPPER.writeValueAsString(out));
        }
    }

    /** The one overlay entry of the module joined to the symbol through the index, with a problem when there isn't. */
    private static Optional<String> entry(Check check, CommitSha overlay, SymbolId symbol, String note) {
        if (check.sources.facts().symbol(overlay, symbol).isEmpty()) {
            check.problems.add("symbol " + Fields.quote(symbol) + " is not in the index at the overlay commit "
                    + overlay.shortHex() + ". Give the id of code the overlay describes");
            return Optional.empty();
        }
        List<SymbolOverlay> joined = check.sources.reader().symbol(symbol, overlay).stream()
                .filter(s -> s.module().equals(check.module))
                .toList();
        List<String> names =
                joined.stream().map(SymbolOverlay::overlaySymbol).distinct().toList();
        if (names.isEmpty()) {
            check.problems.add("no entry of the overlay module " + Fields.quote(check.module) + " is about "
                    + Fields.quote(symbol) + ". Flag a symbol the module describes");
            return Optional.empty();
        }
        if (names.size() > 1) {
            check.problems.add("several entries of " + Fields.quote(check.module) + " are about "
                    + Fields.quote(symbol) + " ("
                    + names.stream().map(Fields::quote).toList()
                    + "), so the flag can't name one");
            return Optional.empty();
        }
        SymbolOverlay one = joined.getFirst();
        if (one.join() != JoinKind.INDEX) {
            check.problems.add("the overlay entry " + Fields.quote(one.overlaySymbol()) + " could not be confirmed"
                    + " through the index: its file does not declare " + Fields.quote(symbol));
            return Optional.empty();
        }
        check.shown.put("entry", one.overlaySymbol());
        one.contract().ifPresent(c -> check.shown.put("contract", c));
        one.logic().ifPresent(l -> check.shown.put("logic", l));
        for (OverlayFlag existing : one.flags()) {
            if (sameNote(existing.note(), note)) {
                ObjectNode shown = Json.MAPPER.createObjectNode();
                shown.put("entry", existing.symbol());
                shown.put("note", existing.note());
                existing.at().ifPresent(at -> shown.put("at", at));
                check.conflict("flag on " + Fields.quote(one.overlaySymbol()), Json.MAPPER.writeValueAsString(shown));
            }
        }
        return Optional.of(one.overlaySymbol());
    }

    /** The first {@code file:line} token of the note, linear in its length. */
    static Optional<Token> evidence(String note) {
        for (String raw : words(note)) {
            String word = trim(raw);
            Matcher m = EVIDENCE.matcher(word);
            if (m.matches()) {
                int start = Integer.parseInt(m.group(2));
                String endText = m.group(3);
                int end = endText == null ? start : Integer.parseInt(endText);
                if (start >= 1 && end >= start) {
                    return Optional.of(new Token(m.group(1), LineRange.of(start, end)));
                }
            }
        }
        return Optional.empty();
    }

    /** The note's words, split on whitespace in one pass. */
    private static List<String> words(String text) {
        List<String> out = new ArrayList<>();
        int start = -1;
        for (int i = 0; i <= text.length(); i++) {
            boolean space = i == text.length() || Character.isWhitespace(text.charAt(i));
            if (space && start >= 0) {
                out.add(text.substring(start, i));
                start = -1;
            } else if (!space && start < 0) {
                start = i;
            }
        }
        return out;
    }

    private static String trim(String word) {
        int from = 0;
        int to = word.length();
        while (from < to && TRIM.indexOf(word.charAt(from)) >= 0) {
            from++;
        }
        while (to > from && TRIM.indexOf(word.charAt(to - 1)) >= 0) {
            to--;
        }
        return word.substring(from, to);
    }

    /**
     * The evidence as a repository path: {@code /}-prefixed is the repository's, otherwise the repository path when
     * it exists at the overlay commit, else relative to the module's scope, as the overlay writes paths.
     */
    private static Optional<RepoPath> resolve(Check check, String written, CommitSha overlay) {
        List<String> candidates = new ArrayList<>();
        if (written.startsWith("/")) {
            candidates.add(written.substring(1));
        } else {
            candidates.add(written);
            check.sources
                    .reader()
                    .module(check.module, overlay)
                    .map(ModuleOverlay::scopePaths)
                    .flatMap(s -> s.stream().findFirst())
                    .ifPresent(scope -> candidates.add(scope + written));
        }
        for (String candidate : candidates) {
            try {
                RepoPath path = RepoPath.of(candidate);
                if (check.sources.git().blobSize(overlay, path).isPresent()) {
                    return Optional.of(path);
                }
            } catch (IllegalArgumentException e) {
                // not a repository path: try the next form
            }
        }
        return Optional.empty();
    }

    private static String text(Check check, CommitSha at, RepoPath path, LineRange lines) {
        if (!(check.lines(at, path) instanceof Check.Lines.Text file)) {
            return "";
        }
        return String.join("\n", file.lines().subList(lines.start() - 1, lines.end()));
    }

    private static String cut(String text) {
        return text.length() <= SHOWN_CHARS ? text : text.substring(0, SHOWN_CHARS) + "…";
    }

    /** Notes are the same when they differ only in case and spacing. */
    static boolean sameNote(String a, String b) {
        return a.strip()
                .replaceAll("\\s+", " ")
                .toLowerCase(Locale.ROOT)
                .equals(b.strip().replaceAll("\\s+", " ").toLowerCase(Locale.ROOT));
    }
}
