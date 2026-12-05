package dev.joao.skeptic.mcp.internal.submit;

import dev.joao.skeptic.core.finding.ReviewScope;
import dev.joao.skeptic.core.model.FindingFileId;
import java.util.List;
import java.util.Optional;

/** Parses finding ids such as {@code 18163-W1} and checks they belong to the review's PR. */
final class FindingIds {
    private FindingIds() {}

    static Optional<FindingFileId> parse(String text, ReviewScope scope, List<String> errors) {
        Optional<FindingFileId> id = FindingFileId.parse(text);
        if (id.isEmpty()) {
            errors.add("id " + Args.quote(text) + " is not a finding id. Use <PR>-<letter><n> with letter B, W, S"
                    + " or N, e.g. " + scope.pr() + "-W1");
            return Optional.empty();
        }
        FindingFileId parsed = id.get();
        if (!parsed.pr().equals(scope.pr())) {
            FindingFileId fixed = new FindingFileId(scope.pr(), parsed.letter(), parsed.n());
            errors.add("id " + parsed + " is for PR " + parsed.pr() + ", but this review is of PR " + scope.pr()
                    + ". Use " + fixed);
            return Optional.empty();
        }
        return id;
    }
}
