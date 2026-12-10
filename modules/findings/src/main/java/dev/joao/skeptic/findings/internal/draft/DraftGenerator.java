package dev.joao.skeptic.findings.internal.draft;

import dev.joao.skeptic.core.finding.FindingStatus;
import dev.joao.skeptic.core.finding.FindingView;
import dev.joao.skeptic.core.model.Anchor;
import dev.joao.skeptic.core.model.AnchorRole;
import dev.joao.skeptic.core.model.FindingKey;
import dev.joao.skeptic.core.model.Severity;
import dev.joao.skeptic.core.model.Side;
import dev.joao.skeptic.findings.anchors.AnchorService;
import dev.joao.skeptic.findings.anchors.Heads;
import dev.joao.skeptic.findings.anchors.RemappedAnchor;
import dev.joao.skeptic.findings.draft.DraftEvent;
import dev.joao.skeptic.findings.draft.ReviewDrafts;
import dev.joao.skeptic.findings.edits.EditPayload;
import dev.joao.skeptic.findings.edits.PendingEdit;
import dev.joao.skeptic.reviewfile.Block;
import dev.joao.skeptic.reviewfile.Finding;
import dev.joao.skeptic.reviewfile.FindingBlock;
import dev.joao.skeptic.reviewfile.Metadata;
import dev.joao.skeptic.reviewfile.ReviewFile;
import dev.joao.skeptic.reviewfile.ReviewFileView;
import dev.joao.skeptic.reviewfile.SectionBlock;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The agent's parts of a draft, from a review file (UX §5, the user's L2 decision of 2026-12-10):
 *
 * <ul>
 *   <li>The body: the Summary and Verdict sections as written, then the open blockers and warnings no comment can
 *       take ("Other findings"), then the open suggestions and nits, which reviewers put in the summary.
 *   <li>The event: from the metadata's {@code Verdict}, else the Verdict section's first line, by the queue's rule
 *       (wave UXa review, UX5-8): {@code Approve} is {@code APPROVE}, {@code Request changes} or {@code Changes
 *       requested} {@code REQUEST_CHANGES}, ignoring case, spacing, emphasis and a final full stop, and anything else,
 *       {@code Approve once 101-W1 is fixed} too, {@code COMMENT}.
 *   <li>Pending human-pass decisions count (UX5-4): a finding with a pending void is left out, a pending severity
 *       change decides whether it is a comment or goes in the body, and a pending text edit replaces the fields it
 *       changes.
 *   <li>A finding id the file has twice is taken once, from its first block (UX5-5).
 *   <li>A comment per open or regressed blocker and warning, at its primary head anchor carried to the draft's head,
 *       when that is a text file the PR changed: {@code **<id> - <title>**}, then its What and Failure. Its id is the
 *       finding's file id, and it is tied to the stored finding.
 * </ul>
 *
 * Field text is the file's Markdown as written, not the parsed view's, which strips backticks and bold. Every text is
 * cleaned of control characters and cut at GitHub's limit, and nothing else is rewritten: the text is the agent's,
 * untrusted, and rendered only by the client.
 */
final class DraftGenerator {
    private static final Pattern SUMMARY = Pattern.compile("#{1,6}\\s*summary\\s*", Pattern.CASE_INSENSITIVE);

    /**
     * A field line of a finding, {@code - **What:** ...}, with the name of its first field. Its value may hold any
     * character, a Unicode line separator too: only {@code \n} ends a line here, as in the file.
     */
    private static final Pattern FIELD_LINE =
            Pattern.compile("[ \\t]*-[ \\t]+\\*\\*([A-Za-z][A-Za-z ]*):\\*\\*.*", Pattern.DOTALL);

    /** Spaces, tabs and line ends around a value. Unicode spaces and separators are the text's own and kept. */
    static String trim(String text) {
        int start = 0;
        int end = text.length();
        while (start < end && " \t\n\r".indexOf(text.charAt(start)) >= 0) {
            start++;
        }
        while (end > start && " \t\n\r".indexOf(text.charAt(end - 1)) >= 0) {
            end--;
        }
        return text.substring(start, end);
    }

    private final AnchorService anchors;
    private final DraftLines lines;

    DraftGenerator(AnchorService anchors, DraftLines lines) {
        this.anchors = anchors;
        this.lines = lines;
    }

    /** The agent's parts, as {@link StoredDraft.Generated}, with no pending decisions. */
    StoredDraft.Generated generate(ReviewFile file, List<FindingView> stored, Heads heads) {
        return generate(file, stored, heads, List.of());
    }

    /** The agent's parts, as {@link StoredDraft.Generated}, with the PR's pending edits applied. */
    StoredDraft.Generated generate(ReviewFile file, List<FindingView> stored, Heads heads, List<PendingEdit> pending) {
        Map<FindingKey, Decisions> decisions = Decisions.of(pending);
        ReviewFileView view = file.buildView();
        Map<String, FindingView> byId = new HashMap<>();
        for (FindingView finding : stored) {
            finding.fileId().ifPresent(id -> byId.putIfAbsent(id.toString(), finding));
        }
        Map<String, FindingBlock> blocks = new HashMap<>();
        for (Block block : file.blocks()) {
            if (block instanceof FindingBlock finding) {
                blocks.putIfAbsent(finding.id().toString(), finding);
            }
        }
        DraftLines.Reads reads = lines.at(heads);
        List<StoredDraft.Comment> comments = new ArrayList<>();
        List<String> other = new ArrayList<>();
        List<String> minor = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (Finding finding : view.findings()) {
            String id = finding.id().toString();
            if (!seen.add(id)) {
                // The first block of an id is the finding: a second one would be a comment the save refuses
                continue;
            }
            Optional<FindingView> known = Optional.ofNullable(byId.get(id));
            Optional<FindingBlock> block = Optional.ofNullable(blocks.get(id));
            Decisions decided = known.map(k -> decisions.getOrDefault(k.key(), Decisions.NONE))
                    .orElse(Decisions.NONE);
            if (!open(finding, known) || decided.voided()) {
                continue;
            }
            Severity severity = decided.severity().orElse(finding.severity());
            Fields fields = Fields.of(finding, block, decided.text());
            boolean major = severity == Severity.BLOCKER || severity == Severity.WARNING;
            if (!major) {
                minor.add(listed(fields));
                continue;
            }
            Optional<StoredDraft.Comment> comment = comments.size() < ReviewDrafts.COMMENTS_MAX
                    ? known.flatMap(k -> comment(fields, k, heads, reads))
                    : Optional.empty();
            if (comment.isPresent()) {
                comments.add(comment.get());
            } else {
                other.add(listed(fields));
            }
        }
        StringBuilder body = new StringBuilder();
        summary(file).ifPresent(s -> section(body, "## Summary", s));
        view.verdict().filter(v -> !v.isBlank()).ifPresent(v -> section(body, "## Verdict", v));
        if (!other.isEmpty()) {
            section(body, "## Other findings", String.join("\n\n", other));
        }
        if (!minor.isEmpty()) {
            section(body, "## Suggestions and nits", String.join("\n\n", minor));
        }
        return new StoredDraft.Generated(DraftText.capped(DraftText.clean(body.toString())), event(view), comments);
    }

    /** Open in the store when the store has it, else as the file's status says. */
    private static boolean open(Finding finding, Optional<FindingView> known) {
        if (known.isPresent()) {
            FindingStatus status = known.get().status();
            return status == FindingStatus.OPEN || status == FindingStatus.REGRESSED;
        }
        String status = finding.status().orElse("Open").strip().toLowerCase(Locale.ROOT);
        return status.startsWith("open") || status.startsWith("regressed");
    }

    /** What a pending edit decided for one finding. */
    private record Decisions(boolean voided, Optional<Severity> severity, Optional<EditPayload.Text> text) {
        static final Decisions NONE = new Decisions(false, Optional.empty(), Optional.empty());

        /** The PR's pending edits by finding, in the order made: a later severity or text edit wins. */
        static Map<FindingKey, Decisions> of(List<PendingEdit> pending) {
            Map<FindingKey, Decisions> out = new HashMap<>();
            for (PendingEdit edit : pending) {
                Decisions now = out.getOrDefault(edit.finding(), NONE);
                Decisions next = switch (edit.payload()) {
                    case EditPayload.VoidFinding v -> new Decisions(true, now.severity(), now.text());
                    case EditPayload.SeverityChange c -> new Decisions(now.voided(), Optional.of(c.to()), now.text());
                    case EditPayload.Text t ->
                        new Decisions(
                                now.voided(),
                                now.severity(),
                                Optional.of(now.text().map(t::over).orElse(t)));
                    default -> now;
                };
                out.put(edit.finding(), next);
            }
            return out;
        }
    }

    /** A finding's id and the fields a comment or the body show, the file's text unless a pending edit changed it. */
    private record Fields(
            String id, String title, Optional<String> where, Optional<String> what, Optional<String> failure) {

        static Fields of(Finding finding, Optional<FindingBlock> block, Optional<EditPayload.Text> edit) {
            return new Fields(
                    finding.id().toString(),
                    edit.flatMap(EditPayload.Text::title)
                            .orElseGet(() -> block.map(FindingBlock::title).orElse(finding.title())),
                    edit.flatMap(EditPayload.Text::where)
                            .or(() -> raw(block, "Where").or(finding::where)),
                    edit.flatMap(EditPayload.Text::what)
                            .or(() -> raw(block, "What").or(finding::what)),
                    edit.flatMap(EditPayload.Text::failure)
                            .or(() -> raw(block, "Failure").or(finding::failure)));
        }
    }

    private Optional<StoredDraft.Comment> comment(
            Fields fields, FindingView known, Heads heads, DraftLines.Reads reads) {
        // A primary head anchor, the one at the draft's head first
        Optional<Anchor> primary = known.anchors().stream()
                .filter(a -> a.role() == AnchorRole.PRIMARY && a.side() == Side.HEAD)
                .min(Comparator.comparing(a -> !a.commit().equals(heads.head())));
        if (primary.isEmpty()) {
            return Optional.empty();
        }
        RemappedAnchor carried = anchors.remap(primary.get(), heads);
        if (carried.after().isEmpty()) {
            return Optional.empty();
        }
        Anchor at = carried.after().get().anchor();
        if (!(reads.check(at.path(), at.side(), at.lines()) instanceof DraftLines.Check.Located located)) {
            return Optional.empty();
        }
        return Optional.of(new StoredDraft.Comment(
                fields.id(),
                Optional.of(known.key()),
                at.path(),
                at.side(),
                at.lines(),
                DraftText.capped(DraftText.clean(text(fields))),
                located.quotedSha256()));
    }

    /** A comment's text: the title in bold, then What and Failure as the file has them. */
    static String text(Finding finding, Optional<FindingBlock> block) {
        return text(Fields.of(finding, block, Optional.empty()));
    }

    private static String text(Fields fields) {
        StringBuilder text = new StringBuilder(heading(fields));
        fields(text, fields);
        return text.toString();
    }

    /** A finding in the body: its comment text with its Where under the title. */
    private static String listed(Fields fields) {
        StringBuilder text = new StringBuilder(heading(fields));
        fields.where()
                .filter(w -> !w.isBlank())
                .ifPresent(w -> text.append("\nWhere: ").append(trim(w)));
        fields(text, fields);
        return text.toString();
    }

    private static String heading(Fields fields) {
        return "**" + fields.id() + " - " + trim(fields.title()) + "**";
    }

    private static void fields(StringBuilder text, Fields fields) {
        fields.what()
                .filter(w -> !w.isBlank())
                .ifPresent(w -> text.append("\n\n").append(trim(w)));
        fields.failure()
                .filter(f -> !f.isBlank())
                .ifPresent(f -> text.append("\n\n**Failure:** ").append(trim(f)));
    }

    /**
     * A field's Markdown as the file has it: the rest of its line and the lines after it, up to the next field line.
     * Empty when the block has no line for the field.
     */
    static Optional<String> raw(Optional<FindingBlock> block, String field) {
        if (block.isEmpty()) {
            return Optional.empty();
        }
        String marker = "**" + field + ":**";
        List<String> all = block.get().rawText().lines().toList();
        for (int i = 0; i < all.size(); i++) {
            Matcher line = FIELD_LINE.matcher(all.get(i));
            if (!line.matches() || !line.group(1).equals(field)) {
                continue;
            }
            StringBuilder value =
                    new StringBuilder(all.get(i).substring(all.get(i).indexOf(marker) + marker.length()));
            for (int j = i + 1;
                    j < all.size() && !FIELD_LINE.matcher(all.get(j)).matches();
                    j++) {
                value.append('\n').append(all.get(j));
            }
            return Optional.of(trim(value.toString()));
        }
        return Optional.empty();
    }

    private static Optional<String> summary(ReviewFile file) {
        for (Block block : file.blocks()) {
            if (block instanceof SectionBlock section
                    && SUMMARY.matcher(section.heading().strip()).matches()
                    && !section.body().isBlank()) {
                return Optional.of(trim(section.body()));
            }
        }
        return Optional.empty();
    }

    private static void section(StringBuilder body, String heading, String text) {
        if (!body.isEmpty()) {
            body.append("\n\n");
        }
        body.append(heading).append("\n\n").append(text);
    }

    /** A Verdict section's own verdict: the bold words its first line starts with, else that whole line. */
    private static final Pattern LEADING_BOLD = Pattern.compile("\\*\\*([^*]+)\\*\\*.*");

    /**
     * The event the verdict asks for: the metadata's word first, as the skill writes one of a few there, else the
     * Verdict section's leading bold words ({@code **Approve.** The changes are solid...}).
     */
    static DraftEvent event(ReviewFileView view) {
        Optional<String> verdict = view.metadata()
                .flatMap(Metadata::verdict)
                .filter(v -> !v.isBlank())
                .or(() -> view.verdict().map(v -> {
                    String first = v.strip().lines().findFirst().orElse("");
                    Matcher bold = LEADING_BOLD.matcher(first);
                    return bold.matches() ? bold.group(1) : first;
                }));
        return verdict.map(DraftGenerator::event).orElse(DraftEvent.COMMENT);
    }

    /**
     * The event a verdict asks for, by the rule the queue's verdict badge uses ({@code ReviewHistory.verdict} in the
     * app): the whole verdict must be the word, so a condition or a qualifier makes it a comment.
     */
    static DraftEvent event(String verdict) {
        String words =
                verdict.replaceAll("[*_`]", "").strip().toLowerCase(Locale.ROOT).replaceAll("\\s+", " ");
        if (words.endsWith(".")) {
            words = words.substring(0, words.length() - 1).strip();
        }
        return switch (words) {
            case "approve" -> DraftEvent.APPROVE;
            case "request changes", "changes requested" -> DraftEvent.REQUEST_CHANGES;
            default -> DraftEvent.COMMENT;
        };
    }
}
