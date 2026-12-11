package dev.joao.skeptic.findings.internal.edits;

import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.findings.edits.EditOrigin;
import dev.joao.skeptic.findings.edits.EditOutcome;
import dev.joao.skeptic.findings.edits.EditPayload;
import dev.joao.skeptic.findings.edits.FindingText;
import dev.joao.skeptic.findings.edits.PendingEdits;
import dev.joao.skeptic.findings.events.EventOperation;
import dev.joao.skeptic.findings.internal.events.EventScope;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * The one writer of inverse edits, the text the user did not type that reaches the review file: a rollback's edits and
 * a reopen's text (THR review T2-3, X-2). Each value goes through the checks of the user's own edit of that kind ({@link
 * HumanText}): one line, no field marker, no unknown id, bounded. A reopen's block, which is the review file's own
 * text, is bounded, has no control character but line breaks and tabs, and names only ids the PR has. The export
 * checks its parse as one finding block with the finding's id.
 */
public final class HumanTextInverse {
    /** The most a reopened finding's block may have, in code points. */
    public static final int BLOCK_MAX = 16_000;

    private static final Pattern CONTROL = Pattern.compile("[\\p{Cc}&&[^\\n\\r\\t]]");

    private HumanTextInverse() {}

    /** What the user's own edit of the payload's kind would refuse in it, ids checked against {@code known}. */
    public static List<String> check(PrNumber pr, EditPayload payload, Set<String> known) {
        List<String> problems = new ArrayList<>();
        switch (payload) {
            case EditPayload.Text t -> {
                t.title().ifPresent(v -> HumanText.checkLine("the title", v, PendingEdits.TITLE_MAX, problems));
                t.where().ifPresent(v -> HumanText.checkField("Where", v, problems));
                t.what().ifPresent(v -> HumanText.checkField("What", v, problems));
                t.failure().ifPresent(v -> HumanText.checkField("Failure", v, problems));
                t.rule().ifPresent(v -> HumanText.checkField("Rule", v, problems));
                ids(pr, known, problems, t.title(), t.where(), t.what(), t.failure(), t.rule());
            }
            case EditPayload.Accept a
            when a.reopens().isPresent() -> {
                problems.addAll(checkReopen(pr, a.text(), known));
                HumanText.checkLine("the reopen's reason", a.reopens().get(), PendingEdits.REASON_MAX, problems);
                ids(pr, known, problems, a.reopens());
            }
            case EditPayload.Accept a -> {
                HumanText.checkText(a.text(), problems);
                ids(pr, known, problems, Optional.of(a.text().title()));
            }
            case EditPayload.VoidFinding v -> {
                HumanText.checkLine("the reason", v.reason(), PendingEdits.REASON_MAX, problems);
                ids(pr, known, problems, Optional.of(v.reason()));
            }
            case EditPayload.SeverityChange c -> {}
            case EditPayload.Add a -> problems.add("an add is never an inverse edit");
        }
        return problems;
    }

    /** {@link #check} for the text a reopen writes when the finding's block is not known. A blank title is allowed. */
    public static List<String> checkReopen(PrNumber pr, FindingText t, Set<String> known) {
        List<String> problems = new ArrayList<>();
        if (!t.title().isBlank()) {
            HumanText.checkLine("the title", t.title(), PendingEdits.TITLE_MAX, problems);
        }
        HumanText.checkField("Where", t.where(), problems);
        HumanText.checkField("What", t.what(), problems);
        t.failure().ifPresent(v -> HumanText.checkField("Failure", v, problems));
        HumanText.checkField("Rule", t.rule(), problems);
        ids(
                pr,
                known,
                problems,
                Optional.of(t.title()),
                Optional.of(t.where()),
                Optional.of(t.what()),
                t.failure(),
                Optional.of(t.rule()));
        return problems;
    }

    /** What makes a finding's stored block unfit to be written back as it is. */
    public static List<String> checkBlock(PrNumber pr, String block, Set<String> known) {
        List<String> problems = new ArrayList<>();
        int length = block.codePointCount(0, block.length());
        if (length > BLOCK_MAX) {
            problems.add("it is longer than " + BLOCK_MAX + " characters: it has " + length);
        }
        if (CONTROL.matcher(block).find()) {
            problems.add("it has a control character");
        }
        HumanText.checkIds(pr, block, known, problems);
        return problems;
    }

    /**
     * Records one inverse edit of {@code s} as {@code by}'s, origin {@code origin}, after the checks of the user's own
     * edit. Runs in the caller's transaction and scope.
     */
    static EditOutcome record(
            SqlitePendingEdits edits,
            EventScope scope,
            EventOperation operation,
            SqlitePendingEdits.Subject s,
            EditPayload payload,
            String by,
            EditOrigin origin) {
        List<String> problems = new ArrayList<>();
        switch (payload) {
            case EditPayload.Text t -> {
                t.title().ifPresent(v -> HumanText.checkLine("the title", v, PendingEdits.TITLE_MAX, problems));
                t.where().ifPresent(v -> HumanText.checkField("Where", v, problems));
                t.what().ifPresent(v -> HumanText.checkField("What", v, problems));
                t.failure().ifPresent(v -> HumanText.checkField("Failure", v, problems));
                t.rule().ifPresent(v -> HumanText.checkField("Rule", v, problems));
                edits.checkIds(
                        s.pr(),
                        problems,
                        t.title().orElse(""),
                        t.where().orElse(""),
                        t.what().orElse(""),
                        t.failure().orElse(""),
                        t.rule().orElse(""));
            }
            case EditPayload.Accept a
            when a.reopens().isPresent() -> {
                FindingText t = a.text();
                if (!t.title().isBlank()) {
                    HumanText.checkLine("the title", t.title(), PendingEdits.TITLE_MAX, problems);
                }
                HumanText.checkField("Where", t.where(), problems);
                HumanText.checkField("What", t.what(), problems);
                t.failure().ifPresent(v -> HumanText.checkField("Failure", v, problems));
                HumanText.checkField("Rule", t.rule(), problems);
                HumanText.checkLine("the reopen's reason", a.reopens().get(), PendingEdits.REASON_MAX, problems);
                edits.checkIds(
                        s.pr(),
                        problems,
                        t.title(),
                        t.where(),
                        t.what(),
                        t.failure().orElse(""),
                        t.rule(),
                        a.reopens().get());
            }
            case EditPayload.VoidFinding v -> {
                HumanText.checkLine("the reason", v.reason(), PendingEdits.REASON_MAX, problems);
                edits.checkIds(s.pr(), problems, v.reason());
            }
            case EditPayload.SeverityChange c -> {}
            case EditPayload.Accept a -> problems.add("an accept is never an inverse edit");
            case EditPayload.Add a -> problems.add("an add is never an inverse edit");
        }
        if (!problems.isEmpty()) {
            return new EditOutcome.Refused(EditOutcome.Refusal.INVALID, problems);
        }
        return edits.record(scope, operation, s, payload, by, origin);
    }

    @SafeVarargs
    private static void ids(PrNumber pr, Set<String> known, List<String> problems, Optional<String>... texts) {
        StringBuilder all = new StringBuilder();
        for (Optional<String> t : texts) {
            t.ifPresent(v -> all.append(v).append('\n'));
        }
        if (HumanText.hasIds(all.toString())) {
            HumanText.checkIds(pr, all.toString(), known, problems);
        }
    }
}
