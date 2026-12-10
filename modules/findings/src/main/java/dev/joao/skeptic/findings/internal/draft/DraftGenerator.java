package dev.joao.skeptic.findings.internal.draft;

import dev.joao.skeptic.core.finding.FindingStatus;
import dev.joao.skeptic.core.finding.FindingView;
import dev.joao.skeptic.core.model.Anchor;
import dev.joao.skeptic.core.model.AnchorRole;
import dev.joao.skeptic.core.model.Severity;
import dev.joao.skeptic.core.model.Side;
import dev.joao.skeptic.findings.anchors.AnchorService;
import dev.joao.skeptic.findings.anchors.Heads;
import dev.joao.skeptic.findings.anchors.RemappedAnchor;
import dev.joao.skeptic.findings.draft.DraftEvent;
import dev.joao.skeptic.findings.draft.ReviewDrafts;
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
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The agent's parts of a draft, from a review file (UX §5, the user's L2 decision of 2026-12-10):
 *
 * <ul>
 *   <li>The body: the Summary and Verdict sections as written, then the open blockers and warnings no comment can
 *       take ("Other findings"), then the open suggestions and nits, which reviewers put in the summary.
 *   <li>The event: from the metadata's {@code Verdict}, else the Verdict section's first line. {@code Approve} is
 *       {@code APPROVE}, a request for changes {@code REQUEST_CHANGES}, anything else {@code COMMENT}.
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

    /** The agent's parts, as {@link StoredDraft.Generated}. */
    StoredDraft.Generated generate(ReviewFile file, List<FindingView> stored, Heads heads) {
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
        for (Finding finding : view.findings()) {
            String id = finding.id().toString();
            Optional<FindingView> known = Optional.ofNullable(byId.get(id));
            Optional<FindingBlock> block = Optional.ofNullable(blocks.get(id));
            if (!open(finding, known)) {
                continue;
            }
            boolean major = finding.severity() == Severity.BLOCKER || finding.severity() == Severity.WARNING;
            if (!major) {
                minor.add(listed(finding, block));
                continue;
            }
            Optional<StoredDraft.Comment> comment = comments.size() < ReviewDrafts.COMMENTS_MAX
                    ? known.flatMap(k -> comment(finding, block, k, heads, reads))
                    : Optional.empty();
            if (comment.isPresent()) {
                comments.add(comment.get());
            } else {
                other.add(listed(finding, block));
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

    private Optional<StoredDraft.Comment> comment(
            Finding finding, Optional<FindingBlock> block, FindingView known, Heads heads, DraftLines.Reads reads) {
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
                finding.id().toString(),
                Optional.of(known.key()),
                at.path(),
                at.side(),
                at.lines(),
                DraftText.capped(DraftText.clean(text(finding, block))),
                located.quotedSha256()));
    }

    /** A comment's text: the title in bold, then What and Failure as the file has them. */
    static String text(Finding finding, Optional<FindingBlock> block) {
        StringBuilder text = new StringBuilder(heading(finding, block));
        fields(text, finding, block);
        return text.toString();
    }

    /** A finding in the body: its comment text with its Where under the title. */
    private static String listed(Finding finding, Optional<FindingBlock> block) {
        StringBuilder text = new StringBuilder(heading(finding, block));
        raw(block, "Where")
                .or(finding::where)
                .filter(w -> !w.isBlank())
                .ifPresent(w -> text.append("\nWhere: ").append(trim(w)));
        fields(text, finding, block);
        return text.toString();
    }

    private static String heading(Finding finding, Optional<FindingBlock> block) {
        return "**" + finding.id() + " - " + trim(block.map(FindingBlock::title).orElse(finding.title())) + "**";
    }

    private static void fields(StringBuilder text, Finding finding, Optional<FindingBlock> block) {
        raw(block, "What")
                .or(finding::what)
                .filter(w -> !w.isBlank())
                .ifPresent(w -> text.append("\n\n").append(trim(w)));
        raw(block, "Failure")
                .or(finding::failure)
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

    /** The event the verdict asks for: the metadata's word first, as the skill writes one of a few there. */
    static DraftEvent event(ReviewFileView view) {
        Optional<String> verdict = view.metadata()
                .flatMap(Metadata::verdict)
                .filter(v -> !v.isBlank())
                .or(() -> view.verdict().map(v -> v.strip().lines().findFirst().orElse("")));
        return verdict.map(DraftGenerator::event).orElse(DraftEvent.COMMENT);
    }

    static DraftEvent event(String verdict) {
        String words = verdict.replaceAll("[*_`]", "").strip().toLowerCase(Locale.ROOT);
        if (words.startsWith("approve")) {
            return DraftEvent.APPROVE;
        }
        if (words.startsWith("request changes") || words.startsWith("changes requested")) {
            return DraftEvent.REQUEST_CHANGES;
        }
        return DraftEvent.COMMENT;
    }
}
