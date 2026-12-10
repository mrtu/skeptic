package dev.joao.skeptic.app.api.code;

import dev.joao.skeptic.app.api.jobs.ApiProblems;
import dev.joao.skeptic.app.api.prs.PrHeads;
import dev.joao.skeptic.core.git.GitObjects;
import dev.joao.skeptic.core.git.TreeEntry;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.RepoPath;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * One directory level at a commit ({@code /api/code/{sha}/tree}), for the workspace's lazy repository tree (UX §1.1,
 * P5). As for {@code /file}, only commits a synced PR head pinned are read and the path must stay inside the
 * repository: the path is looked up in the commit's own tree, so links and submodules are listed and never followed.
 * Names come from the PR's tree and leave only as JSON strings.
 */
@RestController
@RequestMapping(path = "/api/code/{sha}", produces = MediaType.APPLICATION_JSON_VALUE)
public class TreeController {

    /** The most entries one listing sends. A bigger folder says {@code truncated}. */
    static final int MAX_ENTRIES = 2_000;

    /** Folders first, then by name. */
    static final Comparator<TreeEntry> ORDER = Comparator.comparing((TreeEntry e) -> e.kind() != TreeEntry.Kind.DIR)
            .thenComparing(TreeEntry::name);

    private final PrHeads heads;
    private final GitObjects git;

    public TreeController(PrHeads heads, GitObjects git) {
        this.heads = heads;
        this.git = git;
    }

    /** The contract's {@code TreeListing}. {@code path} is empty for the root. */
    public record TreeListingJson(String commit, String path, List<EntryJson> entries, boolean truncated) {}

    /** One entry of a {@link TreeListingJson}. */
    public record EntryJson(String name, String path, String kind) {}

    @GetMapping("/tree")
    public TreeListingJson tree(@PathVariable("sha") String sha, @RequestParam("path") Optional<String> path) {
        CommitSha commit = CodeController.pinned(heads, sha);
        // The root's own listing has the path "", so a client that sends it back asks for the root
        Optional<RepoPath> dir = path.filter(p -> !p.isEmpty()).map(PrHeads::repoPath);
        Optional<List<TreeEntry>> listed = dir.isPresent() ? git.tree(commit, dir.get()) : git.tree(commit);
        List<TreeEntry> entries = listed.orElseThrow(() ->
                ApiProblems.notFound("No folder " + dir.map(RepoPath::value).orElse("/") + " at " + commit.shortHex()));
        List<EntryJson> sorted = entries.stream()
                .sorted(ORDER)
                .limit(MAX_ENTRIES)
                .map(e -> new EntryJson(e.name(), e.path().value(), e.kind().name()))
                .toList();
        return new TreeListingJson(
                commit.hex(), dir.map(RepoPath::value).orElse(""), sorted, entries.size() > MAX_ENTRIES);
    }
}
