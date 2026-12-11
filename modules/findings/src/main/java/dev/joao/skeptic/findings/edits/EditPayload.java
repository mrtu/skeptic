package dev.joao.skeptic.findings.edits;

import dev.joao.skeptic.core.model.Anchor;
import dev.joao.skeptic.core.model.AnchorRole;
import dev.joao.skeptic.core.model.Severity;
import java.util.List;
import java.util.Optional;

/**
 * What one edit does. Each record has its {@link EditKind}: {@link Text} is {@code TEXT} or, with a primary anchor,
 * {@code ANCHOR}, and {@link Accept} is {@code ACCEPT} or, with a reopen reason, {@code REOPEN}. The two THR-2 kinds
 * ride on the records whose shape they share, so this sealed set, which the app's JSON switches over, is unchanged.
 */
public sealed interface EditPayload {

    EditKind kind();

    /** A finding the user added. */
    record Add(HumanFinding finding) implements EditPayload {
        @Override
        public EditKind kind() {
            return EditKind.ADD;
        }
    }

    /**
     * A draft accepted into the review file, with the text it is written with, or a closed finding written back.
     *
     * @param reopens for a {@code REOPEN}: the reason of its {@code Open} log row, "Reopened by the reviewer: <reason>".
     *     The text is then the finding's text as the review file last had it, which the export writes back under the
     *     finding's own id
     */
    record Accept(FindingText text, Optional<String> reopens) implements EditPayload {
        public Accept(FindingText text) {
            this(text, Optional.empty());
        }

        /** A reopen of a closed finding with its stored text. */
        public static Accept reopen(FindingText text, String reason) {
            return new Accept(text, Optional.of(reason));
        }

        @Override
        public EditKind kind() {
            return reopens.isPresent() ? EditKind.REOPEN : EditKind.ACCEPT;
        }
    }

    /** A finding voided, with the reason the log row gives. */
    record VoidFinding(String reason) implements EditPayload {
        @Override
        public EditKind kind() {
            return EditKind.VOID;
        }
    }

    /** A severity change from the severity the finding had when the edit was made. */
    record SeverityChange(Severity from, Severity to) implements EditPayload {
        @Override
        public EditKind kind() {
            return EditKind.SEVERITY;
        }
    }

    /**
     * New values for some of a finding's fields, at least one, or anchors. The export replaces those fields in the
     * finding block and leaves the others. A later text edit of the same finding replaces this one, keeping the fields
     * it does not change.
     *
     * @param anchors {@code RELATED} anchors that support the finding (evidence, a {@code TEXT} edit), or one
     *     {@code PRIMARY} anchor with the {@code where} that names it (an {@code ANCHOR} edit, which moves the finding).
     *     Each at the commit the lines were read at, with the hash of the quoted lines
     */
    record Text(
            Optional<String> title,
            Optional<String> where,
            Optional<String> what,
            Optional<String> failure,
            Optional<String> rule,
            List<Anchor> anchors)
            implements EditPayload {
        public Text {
            anchors = List.copyOf(anchors);
            if (title.isEmpty()
                    && where.isEmpty()
                    && what.isEmpty()
                    && failure.isEmpty()
                    && rule.isEmpty()
                    && anchors.isEmpty()) {
                throw new IllegalArgumentException("a text edit changes at least one field or anchor");
            }
            long primary =
                    anchors.stream().filter(a -> a.role() == AnchorRole.PRIMARY).count();
            if (primary > 1 || (primary == 1 && anchors.size() > 1)) {
                throw new IllegalArgumentException("an anchor edit has one primary anchor and nothing else");
            }
            if (primary == 1 && where.isEmpty()) {
                throw new IllegalArgumentException("an anchor edit names its anchor in the Where");
            }
        }

        /** A text edit with no anchors. */
        public Text(
                Optional<String> title,
                Optional<String> where,
                Optional<String> what,
                Optional<String> failure,
                Optional<String> rule) {
            this(title, where, what, failure, rule, List.of());
        }

        /** An {@code ANCHOR} edit: the finding moves to {@code anchor}, which {@code where} names. */
        public static Text reanchor(String where, Anchor anchor) {
            return new Text(
                    Optional.empty(),
                    Optional.of(where),
                    Optional.empty(),
                    Optional.empty(),
                    Optional.empty(),
                    List.of(anchor));
        }

        /** The new primary anchor of an {@code ANCHOR} edit. */
        public Optional<Anchor> primary() {
            return anchors.stream().filter(a -> a.role() == AnchorRole.PRIMARY).findFirst();
        }

        /** This edit, with the fields and anchors it leaves alone taken from {@code earlier}. */
        public Text over(Text earlier) {
            return new Text(
                    title.or(earlier::title),
                    where.or(earlier::where),
                    what.or(earlier::what),
                    failure.or(earlier::failure),
                    rule.or(earlier::rule),
                    anchors.isEmpty() ? earlier.anchors() : anchors);
        }

        @Override
        public EditKind kind() {
            return primary().isPresent() ? EditKind.ANCHOR : EditKind.TEXT;
        }
    }
}
