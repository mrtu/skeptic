package dev.joao.skeptic.reviewfile.internal.edit;

import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.core.model.Severity;
import dev.joao.skeptic.reviewfile.Block;
import dev.joao.skeptic.reviewfile.DispositionTableBlock;
import dev.joao.skeptic.reviewfile.FindingBlock;
import dev.joao.skeptic.reviewfile.LogEntryBlock;
import dev.joao.skeptic.reviewfile.MetadataBlock;
import dev.joao.skeptic.reviewfile.ParseResult;
import dev.joao.skeptic.reviewfile.ReviewFile;
import dev.joao.skeptic.reviewfile.ReviewFileParser;
import dev.joao.skeptic.reviewfile.SectionBlock;
import dev.joao.skeptic.reviewfile.TitleBlock;
import dev.joao.skeptic.reviewfile.UnknownBlock;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.NavigableSet;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Block-level helpers shared by the editor operations. They mirror how {@code review_lint.py} reads a file. */
final class Blocks {

    private static final Pattern HEADING = Pattern.compile("^(#{1,6})\\s+(.*?)\\s*$");
    // review_lint.py ID_RE: every id-shaped token anywhere in the file counts, whatever its PR number
    private static final Pattern ID = Pattern.compile("\\b(\\d{3,6})-([BWSN])(\\d+)\\b");
    private static final Pattern LINK = Pattern.compile("\\[([^\\]]*)\\]\\([^)]*\\)");
    private static final Pattern NON_DIGIT = Pattern.compile("\\D");
    // The lint matches a severity section by the start of its heading, at level 3 or deeper
    private static final Map<String, Severity> SEVERITY_HEADINGS = Map.of(
            "blockers", Severity.BLOCKER,
            "warnings", Severity.WARNING,
            "suggestions", Severity.SUGGESTION,
            "nitpicks", Severity.NIT);
    private static final String TITLE_PREFIX = "# _\n";

    private Blocks() {}

    /** The text the writer produces for a block. */
    static String text(Block block) {
        return switch (block) {
            case TitleBlock t -> t.rawText();
            case MetadataBlock m -> m.rawText();
            case SectionBlock s -> s.heading() + s.body();
            case FindingBlock f -> f.rawText();
            case LogEntryBlock l -> l.rawText();
            case DispositionTableBlock d -> d.rawText();
            case UnknownBlock u -> u.rawText();
        };
    }

    /** The text the writer produces for a file. */
    static String text(ReviewFile file) {
        StringBuilder out = new StringBuilder();
        file.blocks().forEach(b -> out.append(text(b)));
        return out.toString();
    }

    /** Whether the block's text ends with an empty line, which decides the spacing of an inserted block. */
    static boolean endsWithBlankLine(Block block) {
        return text(block).endsWith("\n\n");
    }

    static int level(SectionBlock section) {
        Matcher m = HEADING.matcher(section.heading().strip());
        return m.matches() ? m.group(1).length() : 0;
    }

    /** The heading text without Markdown and in lower case, as the lint compares it. */
    static String flatHeading(SectionBlock section) {
        Matcher m = HEADING.matcher(section.heading().strip());
        return m.matches() ? stripMarkdown(m.group(2)).toLowerCase(Locale.ROOT) : "";
    }

    static String stripMarkdown(String text) {
        return LINK.matcher(text)
                .replaceAll("$1")
                .replace("`", "")
                .replace("**", "")
                .strip();
    }

    /** The severity a section heading such as {@code #### Warnings (should fix)} stands for. */
    static Optional<Severity> severitySection(Block block) {
        if (!(block instanceof SectionBlock s) || level(s) < 3) {
            return Optional.empty();
        }
        String flat = flatHeading(s);
        return SEVERITY_HEADINGS.entrySet().stream()
                .filter(e -> flat.startsWith(e.getKey()))
                .map(Map.Entry::getValue)
                .findFirst();
    }

    static boolean isReviewLog(Block block) {
        return block instanceof SectionBlock s && flatHeading(s).equals("review log");
    }

    static boolean isFindingsHeading(Block block) {
        return block instanceof SectionBlock s && flatHeading(s).startsWith("findings");
    }

    static boolean isNotVerifiedOrVerdict(Block block) {
        if (!(block instanceof SectionBlock s)) {
            return false;
        }
        String flat = flatHeading(s);
        return flat.startsWith("not verified") || flat.startsWith("verdict");
    }

    /**
     * The blocks of the Findings section: from its heading to the next heading at its level or above, a
     * log entry, or the end of the file.
     */
    record Area(int heading, int end) {}

    static Optional<Area> findingsArea(List<Block> blocks) {
        for (int i = 0; i < blocks.size(); i++) {
            if (blocks.get(i) instanceof SectionBlock findings && isFindingsHeading(findings)) {
                int level = level(findings);
                int end = i + 1;
                while (end < blocks.size() && !endsFindings(blocks.get(end), level)) {
                    end++;
                }
                return Optional.of(new Area(i, end));
            }
        }
        return Optional.empty();
    }

    private static boolean endsFindings(Block block, int findingsLevel) {
        return switch (block) {
            case SectionBlock s -> severitySection(s).isEmpty() && level(s) <= findingsLevel;
            case LogEntryBlock _ -> true;
            case TitleBlock _ -> true;
            case MetadataBlock _ -> true;
            default -> false;
        };
    }

    /** Blocks that belong to the severity section above them: findings and content the parser did not model. */
    static boolean inSection(Block block) {
        return block instanceof FindingBlock || block instanceof UnknownBlock;
    }

    /** Every finding id in the text, as written. The lint wants a row in the newest entry for each (R022). */
    static NavigableSet<String> ids(String text) {
        NavigableSet<String> ids = new TreeSet<>();
        Matcher m = ID.matcher(text);
        while (m.find()) {
            ids.add(m.group());
        }
        return ids;
    }

    /**
     * The highest number used with a letter anywhere in the text. The lint's R042 compares new ids with
     * the previous maximum per letter across every id-shaped token, so the next free number has to as
     * well.
     */
    static OptionalInt maxNumber(String text, Severity letter) {
        Matcher m = ID.matcher(text);
        OptionalInt max = OptionalInt.empty();
        while (m.find()) {
            if (m.group(2).charAt(0) == letter.letter()) {
                int n = Integer.parseInt(m.group(3));
                if (max.isEmpty() || n > max.getAsInt()) {
                    max = OptionalInt.of(n);
                }
            }
        }
        return max;
    }

    /** The PR number in the metadata table's {@code PR} row. */
    static Optional<PrNumber> pr(ReviewFile file) {
        return file.blocks().stream()
                .filter(MetadataBlock.class::isInstance)
                .map(MetadataBlock.class::cast)
                .findFirst()
                .flatMap(m -> Optional.ofNullable(m.rows().get("PR")))
                .map(value -> NON_DIGIT.matcher(value).replaceAll(""))
                .filter(digits -> !digits.isEmpty() && digits.length() < 10)
                .map(Integer::parseInt)
                .filter(n -> n > 0)
                .map(PrNumber::of);
    }

    /**
     * Parses one block's text with the module's parser, so an edited block carries the same parsed fields
     * a fresh parse of the written file would give it.
     *
     * @throws IllegalStateException if the text does not parse to exactly one block of the type, which is
     *     a bug in the editor
     */
    static <T extends Block> T reparse(String text, Class<T> type) {
        ParseResult result = ReviewFileParser.create().parse((TITLE_PREFIX + text).getBytes(StandardCharsets.UTF_8));
        List<Block> blocks = result.file().map(ReviewFile::blocks).orElse(List.of());
        if (!result.problems().isEmpty()
                || blocks.size() != 2
                || !type.isInstance(blocks.get(1))
                || !text(blocks.get(1)).equals(text)) {
            throw new IllegalStateException(
                    "edited text does not parse as one " + type.getSimpleName() + ": " + result.problems());
        }
        return type.cast(blocks.get(1));
    }

    /** A problem with a value that must be one non-blank line, or empty if it is fine. */
    static Optional<String> singleLineProblem(String field, String value) {
        if (value.isBlank()) {
            return Optional.of(field + " is blank");
        }
        if (value.indexOf('\n') >= 0 || value.indexOf('\r') >= 0) {
            return Optional.of(field + " must be one line");
        }
        return Optional.empty();
    }

    /** The singular name used in prose, for example {@code Warning}. */
    static String singular(Severity severity) {
        return switch (severity) {
            case BLOCKER -> "Blocker";
            case WARNING -> "Warning";
            case SUGGESTION -> "Suggestion";
            case NIT -> "Nitpick";
        };
    }

    static Optional<Severity> fromSingular(String word) {
        for (Severity s : Severity.values()) {
            if (singular(s).equalsIgnoreCase(word)) {
                return Optional.of(s);
            }
        }
        return Optional.empty();
    }

    /** The heading of a new severity section, as the skill writes it. The lint needs Nitpicks, not Nits. */
    static String sectionHeading(Severity severity) {
        return switch (severity) {
            case BLOCKER -> "#### Blockers (must fix)\n";
            case WARNING -> "#### Warnings (should fix)\n";
            case SUGGESTION -> "#### Suggestions\n";
            case NIT -> "#### Nitpicks\n";
        };
    }
}
