package dev.joao.skeptic.app.api.drafts;

import dev.joao.skeptic.app.api.jobs.ApiProblems;
import dev.joao.skeptic.app.api.prs.PrHeads;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.FindingKey;
import dev.joao.skeptic.core.model.LineRange;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.model.Side;
import dev.joao.skeptic.findings.draft.DraftEvent;
import dev.joao.skeptic.findings.draft.DraftInput;
import dev.joao.skeptic.findings.draft.Regeneration;
import dev.joao.skeptic.findings.draft.ReviewDrafts;
import dev.joao.skeptic.findings.draft.SaveResult;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.JsonNode;

/**
 * The GitHub review the user prepares (UX §5): read, save whole, regenerate. The session token guards the two writes
 * ({@code SessionTokenFilter}). Text is stored as given apart from control characters and leaves only as JSON
 * strings. Skeptic never posts it (N2).
 */
@RestController
public class DraftsController {

    private final PrHeads heads;
    private final ReviewDrafts drafts;

    public DraftsController(PrHeads heads, ReviewDrafts drafts) {
        this.heads = heads;
        this.drafts = drafts;
    }

    /** The PR's draft, generated from the promoted review file on the first read. */
    @GetMapping(path = "/api/prs/{n}/draft", produces = MediaType.APPLICATION_JSON_VALUE)
    public DraftJson get(@PathVariable("n") String n) {
        PrNumber pr = heads.pr(n);
        return drafts.get(pr).map(DraftJson::of).orElseThrow(() -> notSynced(n));
    }

    /** Saves the whole draft at the version it was read. */
    @PutMapping(
            path = "/api/prs/{n}/draft",
            consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    public DraftJson save(@PathVariable("n") String n, @RequestBody JsonNode body) {
        PrNumber pr = heads.pr(n);
        return switch (drafts.save(input(pr, body))) {
            case SaveResult.Saved saved -> DraftJson.of(saved.draft());
            case SaveResult.Conflict conflict -> throw DraftProblems.conflict(conflict.current());
            case SaveResult.Invalid invalid -> throw DraftProblems.invalid(invalid.errors());
            case SaveResult.NotSynced unused -> throw notSynced(n);
        };
    }

    /** Rebuilds the agent's parts from the review file as it is now, keeping the user's. */
    @PostMapping(
            path = "/api/prs/{n}/draft/regenerate",
            consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    public DraftJson.RegenerationJson regenerate(@PathVariable("n") String n, @RequestBody JsonNode body) {
        PrNumber pr = heads.pr(n);
        if (!body.isObject()) {
            throw ApiProblems.badRequest("The body is an object with the version read");
        }
        long version = version(body);
        return switch (drafts.regenerate(pr, version)) {
            case Regeneration.Regenerated done ->
                new DraftJson.RegenerationJson(DraftJson.of(done.draft()), done.changed(), done.kept(), done.dropped());
            case Regeneration.Conflict conflict -> throw DraftProblems.conflict(conflict.current());
            case Regeneration.NoReview unused -> throw ApiProblems.notFound("PR " + n + " has no review file");
            case Regeneration.NotSynced unused -> throw notSynced(n);
        };
    }

    private static RuntimeException notSynced(String n) {
        return ApiProblems.notFound("PR " + n + " is not synced");
    }

    /**
     * The draft as sent. {@code outdated}, {@code generatedFrom}, the origins and each comment's {@code anchorState}
     * are the server's, so they are ignored. Anything malformed is a 400 that names the field.
     */
    static DraftInput input(PrNumber pr, JsonNode body) {
        if (!body.isObject()) {
            throw ApiProblems.badRequest("A draft is an object");
        }
        JsonNode number = body.get("pr");
        if (number != null && !(number.isIntegralNumber() && number.asLong() == pr.value())) {
            throw ApiProblems.badRequest("pr is not " + pr.value());
        }
        CommitSha head =
                PrHeads.sha(text(body, "head")).orElseThrow(() -> ApiProblems.badRequest("head is not a commit"));
        DraftEvent event = enumOf(DraftEvent.class, text(body, "event"), "event");
        JsonNode comments = body.get("comments");
        if (comments == null || !comments.isArray()) {
            throw ApiProblems.badRequest("comments must be an array");
        }
        if (comments.size() > ReviewDrafts.COMMENTS_MAX) {
            throw ApiProblems.badRequest(
                    comments.size() + " comments, over GitHub's " + ReviewDrafts.COMMENTS_MAX + " for one review");
        }
        List<DraftInput.Comment> parsed = new ArrayList<>();
        for (JsonNode comment : comments) {
            parsed.add(comment(comment));
        }
        return new DraftInput(pr, head, version(body), event, text(body, "body"), parsed);
    }

    private static DraftInput.Comment comment(JsonNode node) {
        if (!node.isObject()) {
            throw ApiProblems.badRequest("A comment is an object");
        }
        Optional<FindingKey> finding = Optional.empty();
        JsonNode key = node.get("finding");
        if (key != null && !key.isNull()) {
            if (!key.isString()) {
                throw ApiProblems.badRequest("finding must be a finding key");
            }
            try {
                finding = Optional.of(FindingKey.of(key.asString()));
            } catch (IllegalArgumentException e) {
                throw ApiProblems.badRequest("finding must be a finding key");
            }
        }
        RepoPath path = PrHeads.repoPath(text(node, "path"));
        Side side = enumOf(Side.class, text(node, "side"), "side");
        JsonNode lines = node.get("lines");
        if (lines == null || !lines.isObject()) {
            throw ApiProblems.badRequest("lines must be an object with start and end");
        }
        int start = line(lines, "start");
        int end = line(lines, "end");
        if (end < start) {
            throw ApiProblems.badRequest("lines end before they start");
        }
        JsonNode posted = node.get("posted");
        if (posted != null && !posted.isBoolean()) {
            throw ApiProblems.badRequest("posted must be true or false");
        }
        return new DraftInput.Comment(
                text(node, "id"),
                finding,
                path,
                side,
                LineRange.of(start, end),
                text(node, "body"),
                posted != null && posted.asBoolean());
    }

    private static long version(JsonNode body) {
        JsonNode version = body.get("version");
        if (version == null || !version.isIntegralNumber() || !version.canConvertToLong() || version.asLong() < 0) {
            throw ApiProblems.badRequest("version must be the whole number the draft was read at");
        }
        return version.asLong();
    }

    private static int line(JsonNode lines, String field) {
        JsonNode value = lines.get(field);
        if (value == null || !value.isIntegralNumber() || !value.canConvertToInt() || value.asInt() < 1) {
            throw ApiProblems.badRequest("lines." + field + " must be a line number from 1");
        }
        return value.asInt();
    }

    private static String text(JsonNode node, String field) {
        JsonNode value = node.get(field);
        if (value == null || !value.isString()) {
            throw ApiProblems.badRequest(field + " must be a string");
        }
        return value.asString();
    }

    private static <E extends Enum<E>> E enumOf(Class<E> type, String value, String field) {
        for (E constant : type.getEnumConstants()) {
            if (constant.name().equals(value)) {
                return constant;
            }
        }
        throw ApiProblems.badRequest(field + " is not one of the contract's values");
    }
}
