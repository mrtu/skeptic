package dev.joao.skeptic.app.poller;

import dev.joao.skeptic.cli.GitHubCli;
import dev.joao.skeptic.core.job.JobType;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.core.pr.PrSnapshot;
import dev.joao.skeptic.core.pr.PrSnapshots;
import dev.joao.skeptic.core.process.ProcessResult;
import dev.joao.skeptic.jobs.EnqueueRequest;
import dev.joao.skeptic.jobs.JobPriority;
import dev.joao.skeptic.jobs.JobQueue;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.TreeSet;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import lombok.extern.slf4j.Slf4j;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.SerializationFeature;
import tools.jackson.databind.json.JsonMapper;

/**
 * One poll of GitHub for the PRs waiting on the user's review (DESIGN §5.4): {@code gh search prs
 * --review-requested=@me --state=open} in the configured repository, then {@code gh pr view <n> --json
 * headRefOid,baseRefName} for each, since the search can't give the head. A PR whose head is not its latest synced
 * head (or that was never synced) gets a {@code SYNC} at poller priority for that head. The analyse job follows the
 * sync (WF-5). Reviews are never started.
 *
 * <p>Only read verbs, through {@link GitHubCli}'s allow list: nothing here writes to GitHub (DESIGN N2). Every value
 * gh returns is checked before it reaches a job: PR numbers, 40-hex heads and branch-name bases. A failed search or
 * view is logged and left for the next poll.
 */
@Slf4j
public final class PrPoller {

    /** The most PRs one search lists. */
    static final int SEARCH_LIMIT = 100;

    private static final JsonMapper JSON = JsonMapper.builder()
            .enable(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS)
            .build();
    private static final Pattern SHA = Pattern.compile("[0-9a-f]{40}");
    private static final Pattern BRANCH = Pattern.compile("[A-Za-z0-9._/-]{1,200}");
    private static final Pattern REPO = Pattern.compile("[A-Za-z0-9_.-]{1,100}/[A-Za-z0-9_.-]{1,100}");

    /**
     * Where the poller looks.
     *
     * @param repo {@code owner/name}, the repository the search is limited to and the views read
     * @param workingDirectory where gh runs. Nothing there is read
     */
    public record Settings(String repo, Path workingDirectory) {
        public Settings {
            if (!REPO.matcher(repo).matches() || repo.contains("..")) {
                throw new IllegalArgumentException("not an owner/name GitHub repository: " + repo);
            }
        }

        /** {@code owner/name} of an {@code https://github.com/owner/name} URL, with or without {@code .git}. */
        public static Optional<String> repoOf(String githubUrl) {
            String prefix = "https://github.com/";
            if (!githubUrl.startsWith(prefix)) {
                return Optional.empty();
            }
            String rest = githubUrl.substring(prefix.length());
            while (rest.endsWith("/")) {
                rest = rest.substring(0, rest.length() - 1);
            }
            if (rest.endsWith(".git")) {
                rest = rest.substring(0, rest.length() - ".git".length());
            }
            return REPO.matcher(rest).matches() && !rest.contains("..") ? Optional.of(rest) : Optional.empty();
        }
    }

    /**
     * What one poll did.
     *
     * @param found the PRs the search listed
     * @param enqueued the PRs a sync was enqueued for, at a new head
     * @param failures the PRs gh could not view, and a failed search
     */
    public record Poll(int found, List<Integer> enqueued, List<String> failures) {
        public Poll {
            enqueued = List.copyOf(enqueued);
            failures = List.copyOf(failures);
        }
    }

    private final GitHubCli gh;
    private final PrSnapshots snapshots;
    private final Supplier<JobQueue> queue;
    private final Settings settings;

    public PrPoller(GitHubCli gh, PrSnapshots snapshots, Supplier<JobQueue> queue, Settings settings) {
        this.gh = gh;
        this.snapshots = snapshots;
        this.queue = queue;
        this.settings = settings;
    }

    /** One poll. Never throws for gh: a failure is in the answer and the log. */
    public Poll poll() {
        List<Integer> prs;
        try {
            prs = search();
        } catch (RuntimeException e) {
            log.warn("PR poller: gh search prs failed, trying again at the next poll: {}", e.getMessage());
            return new Poll(0, List.of(), List.of("search: " + e.getMessage()));
        }
        List<Integer> enqueued = new ArrayList<>();
        List<String> failures = new ArrayList<>();
        for (int pr : prs) {
            try {
                if (syncIfMoved(pr)) {
                    enqueued.add(pr);
                }
            } catch (RuntimeException e) {
                log.warn("PR poller: PR {} skipped, trying again at the next poll: {}", pr, e.getMessage());
                failures.add(pr + ": " + e.getMessage());
            }
        }
        return new Poll(prs.size(), enqueued, failures);
    }

    /** The open PRs whose review is requested from the user, by number, each once. */
    private List<Integer> search() {
        ProcessResult result = gh.run(
                settings.workingDirectory(),
                "search",
                "prs",
                "--review-requested=@me",
                "--state=open",
                "--repo",
                settings.repo(),
                "--json",
                "number",
                "--limit",
                String.valueOf(SEARCH_LIMIT));
        if (!result.succeeded()) {
            throw new IllegalStateException("exit " + result.exitCode() + ": " + firstLine(result.stderrText()));
        }
        JsonNode list = JSON.readTree(result.stdoutText());
        if (list == null || !list.isArray()) {
            throw new IllegalStateException("gh search prs did not answer a JSON array");
        }
        TreeSet<Integer> numbers = new TreeSet<>();
        for (JsonNode item : list) {
            JsonNode number = item.path("number");
            if (number.isInt() && number.intValue() > 0) {
                numbers.add(number.intValue());
            }
        }
        return List.copyOf(numbers);
    }

    /** Enqueues a sync when the PR's head is not its latest synced head. */
    private boolean syncIfMoved(int number) {
        ProcessResult result = gh.run(
                settings.workingDirectory(),
                "pr",
                "view",
                String.valueOf(number),
                "--repo",
                settings.repo(),
                "--json",
                "headRefOid,baseRefName");
        if (!result.succeeded()) {
            throw new IllegalStateException(
                    "gh pr view exit " + result.exitCode() + ": " + firstLine(result.stderrText()));
        }
        JsonNode view = JSON.readTree(result.stdoutText());
        String head = view == null ? "" : view.path("headRefOid").asString("");
        if (!SHA.matcher(head).matches()) {
            throw new IllegalStateException("gh pr view gave no head commit");
        }
        PrNumber pr = PrNumber.of(number);
        Optional<PrSnapshot> latest = snapshots.latest(pr);
        if (latest.isPresent() && latest.get().head().equals(CommitSha.of(head))) {
            return false;
        }
        String base = view.path("baseRefName").asString("");
        String baseRef = BRANCH.matcher(base).matches() && !base.startsWith("-") && !base.contains("..")
                ? base
                : latest.map(PrSnapshot::baseRef).orElse("master");
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("pr", number);
        params.put("baseRef", baseRef);
        params.put(
                "stackParents",
                latest.map(s -> s.context().stackParents().stream()
                                .map(PrNumber::value)
                                .toList())
                        .orElse(List.of()));
        queue.get()
                .enqueue(new EnqueueRequest(
                        JobType.SYNC,
                        OptionalInt.of(number),
                        head,
                        JSON.writeValueAsString(params),
                        JobPriority.POLLER));
        log.info(
                "PR poller: PR {} is at {}, {}: sync enqueued",
                number,
                head.substring(0, 10),
                latest.map(s -> "synced at " + s.head().shortHex()).orElse("never synced"));
        return true;
    }

    private static String firstLine(String text) {
        String line = text.strip().lines().findFirst().orElse("");
        return line.length() > 200 ? line.substring(0, 200) + "…" : line;
    }
}
