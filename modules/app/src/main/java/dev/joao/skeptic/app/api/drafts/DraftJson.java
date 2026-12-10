package dev.joao.skeptic.app.api.drafts;

import com.fasterxml.jackson.annotation.JsonInclude;
import dev.joao.skeptic.findings.draft.DraftComment;
import dev.joao.skeptic.findings.draft.ReviewDraft;
import java.util.List;
import java.util.Optional;

/**
 * The contract's {@code ReviewDraft}. Bodies are the agent's and the user's Markdown, untrusted, and leave only as
 * JSON strings for the client's sanitised preview and pre-post check.
 */
@JsonInclude(JsonInclude.Include.NON_ABSENT)
public record DraftJson(
        int pr,
        String head,
        long version,
        String event,
        String body,
        String bodyOrigin,
        List<CommentJson> comments,
        Optional<GeneratedFromJson> generatedFrom,
        boolean outdated,
        boolean reviewChanged,
        Optional<String> generatedBody) {

    /** The contract's {@code DraftComment}. */
    @JsonInclude(JsonInclude.Include.NON_ABSENT)
    public record CommentJson(
            String id,
            Optional<String> finding,
            String path,
            String side,
            LinesJson lines,
            String body,
            String origin,
            Optional<String> anchorState,
            boolean posted,
            Optional<LinesJson> latestLines) {}

    public record LinesJson(int start, int end) {}

    public record GeneratedFromJson(String sha256, String at) {}

    /** The contract's {@code DraftRegeneration}. */
    public record RegenerationJson(DraftJson draft, List<String> changed, List<String> kept, List<String> dropped) {}

    static DraftJson of(ReviewDraft draft) {
        return new DraftJson(
                draft.pr().value(),
                draft.head().hex(),
                draft.version(),
                draft.event().name(),
                draft.body(),
                draft.bodyOrigin().name(),
                draft.comments().stream().map(DraftJson::of).toList(),
                draft.generatedFrom().map(g -> new GeneratedFromJson(g.sha256(), g.at().toString())),
                draft.outdated(),
                draft.reviewChanged(),
                draft.generatedBody());
    }

    private static CommentJson of(DraftComment c) {
        return new CommentJson(
                c.id(),
                c.finding().map(f -> f.value()),
                c.path().value(),
                c.side().name(),
                new LinesJson(c.lines().start(), c.lines().end()),
                c.body(),
                c.origin().name(),
                c.anchorState().map(Enum::name),
                c.posted(),
                c.latestLines().map(l -> new LinesJson(l.start(), l.end())));
    }
}
