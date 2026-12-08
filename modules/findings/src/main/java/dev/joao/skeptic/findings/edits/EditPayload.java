package dev.joao.skeptic.findings.edits;

import dev.joao.skeptic.core.model.Severity;
import java.util.Optional;

/** What one edit does. Each {@link EditKind} has one record. */
public sealed interface EditPayload {

    EditKind kind();

    /** A finding the user added. */
    record Add(HumanFinding finding) implements EditPayload {
        @Override
        public EditKind kind() {
            return EditKind.ADD;
        }
    }

    /** A draft accepted into the review file, with the text it is written with. */
    record Accept(FindingText text) implements EditPayload {
        @Override
        public EditKind kind() {
            return EditKind.ACCEPT;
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
     * New values for some of a finding's fields, at least one. The export replaces those fields in the finding block
     * and leaves the others. A later text edit of the same finding replaces this one, keeping the fields it does not
     * change.
     */
    record Text(
            Optional<String> title,
            Optional<String> where,
            Optional<String> what,
            Optional<String> failure,
            Optional<String> rule)
            implements EditPayload {
        public Text {
            if (title.isEmpty() && where.isEmpty() && what.isEmpty() && failure.isEmpty() && rule.isEmpty()) {
                throw new IllegalArgumentException("a text edit changes at least one field");
            }
        }

        /** This edit, with the fields it leaves alone taken from {@code earlier}. */
        public Text over(Text earlier) {
            return new Text(
                    title.or(earlier::title),
                    where.or(earlier::where),
                    what.or(earlier::what),
                    failure.or(earlier::failure),
                    rule.or(earlier::rule));
        }

        @Override
        public EditKind kind() {
            return EditKind.TEXT;
        }
    }
}
