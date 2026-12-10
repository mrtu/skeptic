package dev.joao.skeptic.app.api.code;

import com.fasterxml.jackson.annotation.JsonInclude;
import dev.joao.skeptic.app.api.code.CodeJson.IndexStateJson;
import dev.joao.skeptic.app.api.jobs.ApiProblems;
import dev.joao.skeptic.app.api.prs.PrHeads;
import dev.joao.skeptic.core.code.CodeFacts;
import dev.joao.skeptic.core.code.IndexBusyException;
import dev.joao.skeptic.core.git.GitObjects;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.RepoPath;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.Optional;
import java.util.OptionalLong;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * A file at a commit ({@code /api/code/{sha}/file}), for the focused file's editor. Only commits a synced PR head
 * pinned (its head, merge-base and base tip) are read, and the path must stay inside the repository, so the endpoint
 * is no general reader of the clone. Content is untrusted and leaves only as a JSON string.
 */
@lombok.extern.slf4j.Slf4j
@RestController
@RequestMapping(path = "/api/code/{sha}", produces = MediaType.APPLICATION_JSON_VALUE)
public class CodeController {

    /** Files above this are sent without content ({@code tooLarge}), as the editor would not cope anyway. */
    static final long MAX_CONTENT_BYTES = 4L * 1024 * 1024;

    /** git's own test for binary content: a NUL within the first 8000 bytes. */
    static final int BINARY_PROBE = 8000;

    private final PrHeads heads;
    private final GitObjects git;
    private final CodeFacts facts;

    public CodeController(PrHeads heads, GitObjects git, CodeFacts facts) {
        this.heads = heads;
        this.git = git;
        this.facts = facts;
    }

    /**
     * The contract's {@code SourceFile}.
     *
     * @param index the commit's index state, so the editor can say navigation has nothing to show on a commit that is
     *     not indexed, indexing or failed instead of reading that as nothing found (UI4-1)
     * @param indexed true when the state is {@code READY}. The contract's earlier form of {@code index}, kept until
     *     the UI reads the state
     */
    @JsonInclude(JsonInclude.Include.NON_ABSENT)
    public record SourceFileJson(
            String commit,
            String path,
            boolean binary,
            Optional<String> content,
            Optional<Boolean> tooLarge,
            IndexStateJson index,
            boolean indexed) {

        SourceFileJson(
                CommitSha commit,
                RepoPath path,
                boolean binary,
                Optional<String> content,
                Optional<Boolean> tooLarge,
                IndexStateJson index) {
            this(commit.hex(), path.value(), binary, content, tooLarge, index, index.ready());
        }
    }

    @GetMapping("/file")
    public SourceFileJson file(@PathVariable("sha") String sha, @RequestParam("path") String path) {
        CommitSha commit = pinned(heads, sha);
        RepoPath repoPath = PrHeads.repoPath(path);
        OptionalLong size = git.blobSize(commit, repoPath);
        if (size.isEmpty()) {
            throw ApiProblems.notFound("No file " + path + " at " + commit.shortHex());
        }
        IndexStateJson index;
        try {
            index = IndexStateJson.of(commit, facts.status(commit));
        } catch (IndexBusyException e) {
            // Git serves the file whatever the index does: a busy index never costs the editor its file (NX-1)
            index = IndexStateJson.unknown(commit);
        } catch (RuntimeException e) {
            // Nor does an index that can't be read at all (wave UXa review, F22 smaller): said in the log, UNKNOWN here
            log.warn("The index state of {} could not be read, the file is served without it", commit.shortHex(), e);
            index = IndexStateJson.unknown(commit);
        }
        if (size.getAsLong() > MAX_CONTENT_BYTES) {
            return new SourceFileJson(commit, repoPath, false, Optional.empty(), Optional.of(true), index);
        }
        byte[] bytes = git.blob(commit, repoPath)
                .orElseThrow(() -> ApiProblems.notFound("No file " + path + " at " + commit.shortHex()));
        Optional<String> text = isBinary(bytes) ? Optional.empty() : utf8(bytes);
        return new SourceFileJson(commit, repoPath, text.isEmpty(), text, Optional.empty(), index);
    }

    /**
     * The commit, if a synced PR head pinned it (its head, merge-base or base tip), or a 404. Every code endpoint reads
     * only these, so the browser can't use them to read the clone at large.
     */
    static CommitSha pinned(PrHeads heads, String sha) {
        return PrHeads.sha(sha)
                .filter(heads::isPinned)
                .orElseThrow(() -> ApiProblems.notFound("Not a commit a synced PR pinned: " + sha));
    }

    static boolean isBinary(byte[] bytes) {
        int probe = Math.min(bytes.length, BINARY_PROBE);
        for (int i = 0; i < probe; i++) {
            if (bytes[i] == 0) {
                return true;
            }
        }
        return false;
    }

    /** The content as UTF-8, or empty when it is not valid UTF-8, which the editor treats as binary. */
    static Optional<String> utf8(byte[] bytes) {
        try {
            return Optional.of(StandardCharsets.UTF_8
                    .newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(bytes))
                    .toString());
        } catch (CharacterCodingException e) {
            return Optional.empty();
        }
    }
}
