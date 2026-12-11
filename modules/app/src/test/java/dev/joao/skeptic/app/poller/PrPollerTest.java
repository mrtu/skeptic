package dev.joao.skeptic.app.poller;

import static dev.joao.skeptic.core.testing.ScriptedProcessRunner.cmd;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.joao.skeptic.cli.GitHubCli;
import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.job.JobStatus;
import dev.joao.skeptic.core.job.JobType;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.core.pr.PrContext;
import dev.joao.skeptic.core.pr.PrSnapshot;
import dev.joao.skeptic.core.process.ProcessResult;
import dev.joao.skeptic.core.process.ProcessSpec;
import dev.joao.skeptic.core.testing.InMemoryPrSnapshots;
import dev.joao.skeptic.core.testing.ScriptedProcessRunner;
import dev.joao.skeptic.jobs.EnqueueRequest;
import dev.joao.skeptic.jobs.Job;
import dev.joao.skeptic.jobs.JobPriority;
import dev.joao.skeptic.jobs.JobQueue;
import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.OptionalLong;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * {@link PrPoller} over a {@link ScriptedProcessRunner} standing in for gh: no network, no gh. The search lists PRs
 * 7, 8 and 9: 7 moved since its sync, 8 did not, 9 was never synced.
 */
class PrPollerTest {

    static final String REPO = "example/netspring";
    static final Path WORK = Path.of("/nonexistent/skeptic-test/data");
    static final String OLD = "1".repeat(40);
    static final String NEW = "2".repeat(40);
    static final String SAME = "3".repeat(40);
    static final String NINE = "4".repeat(40);

    final InMemoryPrSnapshots snapshots = new InMemoryPrSnapshots();
    final List<EnqueueRequest> enqueued = new CopyOnWriteArrayList<>();
    final JsonMapper json = JsonMapper.builder().build();

    ScriptedProcessRunner gh() {
        return new ScriptedProcessRunner()
                .on(cmd("gh", "search", "prs"), ProcessResult.ok("[{\"number\": 9}, {\"number\": 7}, {\"number\": 8}]"))
                .on(cmd("gh", "pr", "view", "7"), view(NEW, "release/1.2"))
                .on(cmd("gh", "pr", "view", "8"), view(SAME, "master"))
                .on(cmd("gh", "pr", "view", "9"), view(NINE, "master"));
    }

    static ProcessResult view(String head, String base) {
        return ProcessResult.ok("{\"headRefOid\": \"" + head + "\", \"baseRefName\": \"" + base + "\"}");
    }

    PrPoller poller(ScriptedProcessRunner runner) {
        snapshots.save(snapshot(7, OLD, List.of(PrNumber.of(5))));
        snapshots.save(snapshot(8, SAME, List.of()));
        return new PrPoller(new GitHubCli(runner), snapshots, this::queue, new PrPoller.Settings(REPO, WORK));
    }

    @Test
    void aNewHeadEnqueuesASyncAtPollerPriorityAndAnUnchangedOneNothing() {
        ScriptedProcessRunner runner = gh();

        PrPoller.Poll poll = poller(runner).poll();

        assertThat(poll.found()).isEqualTo(3);
        assertThat(poll.enqueued()).containsExactly(7, 9);
        assertThat(poll.failures()).isEmpty();
        assertThat(enqueued).hasSize(2);
        EnqueueRequest seven = enqueued.get(0);
        assertThat(seven.type()).isEqualTo(JobType.SYNC);
        assertThat(seven.prNumber()).isEqualTo(OptionalInt.of(7));
        assertThat(seven.headSha()).isEqualTo(NEW);
        assertThat(seven.priority()).isEqualTo(JobPriority.POLLER);
        JsonNode params = json.readTree(seven.params());
        assertThat(params.get("pr").asInt()).isEqualTo(7);
        assertThat(params.get("baseRef").asString()).isEqualTo("release/1.2");
        assertThat(params.get("stackParents").get(0).asInt())
                .as("kept from the last sync")
                .isEqualTo(5);
        assertThat(seven.params())
                .as("keys in the API's canonical order")
                .isEqualTo("{\"baseRef\":\"release/1.2\",\"pr\":7,\"stackParents\":[5]}");
        EnqueueRequest nine = enqueued.get(1);
        assertThat(nine.headSha()).isEqualTo(NINE);
        assertThat(json.readTree(nine.params()).get("stackParents")).isEmpty();
    }

    @Test
    void ghIsAskedOnlyReadVerbsInTheConfiguredRepository() {
        ScriptedProcessRunner runner = gh();

        poller(runner).poll();

        List<List<String>> commands =
                runner.calls().stream().map(ProcessSpec::command).toList();
        assertThat(commands.getFirst())
                .containsExactly(
                        "gh",
                        "search",
                        "prs",
                        "--review-requested=@me",
                        "--state=open",
                        "--repo",
                        REPO,
                        "--json",
                        "number",
                        "--limit",
                        "100");
        assertThat(commands.subList(1, commands.size()))
                .as("one view per PR, by number")
                .containsExactly(
                        List.of("gh", "pr", "view", "7", "--repo", REPO, "--json", "headRefOid,baseRefName"),
                        List.of("gh", "pr", "view", "8", "--repo", REPO, "--json", "headRefOid,baseRefName"),
                        List.of("gh", "pr", "view", "9", "--repo", REPO, "--json", "headRefOid,baseRefName"));
        assertThat(runner.calls())
                .allSatisfy(spec -> assertThat(spec.workingDirectory()).isEqualTo(WORK));
    }

    @Test
    void aFailedSearchIsLoggedAndNothingHappens() {
        ScriptedProcessRunner runner = new ScriptedProcessRunner()
                .on(cmd("gh", "search", "prs"), ProcessResult.failed(1, "HTTP 502: Bad Gateway\nmore"));

        PrPoller.Poll poll = poller(runner).poll();

        assertThat(poll.found()).isZero();
        assertThat(poll.failures()).containsExactly("search: exit 1: HTTP 502: Bad Gateway");
        assertThat(enqueued).isEmpty();
    }

    @Test
    void ghMissingIsAFailureNotAnException() {
        PrPoller.Poll poll = poller(new ScriptedProcessRunner()).poll();

        assertThat(poll.failures()).singleElement().satisfies(f -> assertThat(f).startsWith("search: "));
        assertThat(enqueued).isEmpty();
    }

    @Test
    void onePrThatFailsLeavesTheOthersToSync() {
        ScriptedProcessRunner runner = new ScriptedProcessRunner()
                .on(cmd("gh", "search", "prs"), ProcessResult.ok("[{\"number\": 7}, {\"number\": 9}]"))
                .on(cmd("gh", "pr", "view", "7"), ProcessResult.failed(1, "not found"))
                .on(cmd("gh", "pr", "view", "9"), view(NINE, "master"));

        PrPoller.Poll poll = poller(runner).poll();

        assertThat(poll.enqueued()).containsExactly(9);
        assertThat(poll.failures()).containsExactly("7: gh pr view exit 1: not found");
    }

    @Test
    void whatGhAnswersIsCheckedBeforeItReachesAJob() {
        ScriptedProcessRunner runner = new ScriptedProcessRunner()
                .on(
                        cmd("gh", "search", "prs"),
                        ProcessResult.ok(
                                "[{\"number\": 9}, {\"number\": -1}, {\"number\": \"7\"}, {}, {\"number\": 11}]"))
                .on(cmd("gh", "pr", "view", "9"), view("--upload-pack=evil", "master"))
                .on(cmd("gh", "pr", "view", "11"), view(NEW, "--exec=x"));

        PrPoller.Poll poll = poller(runner).poll();

        assertThat(poll.found()).as("only positive PR numbers").isEqualTo(2);
        assertThat(poll.failures()).containsExactly("9: gh pr view gave no head commit");
        assertThat(enqueued).singleElement().satisfies(r -> {
            assertThat(r.prNumber()).isEqualTo(OptionalInt.of(11));
            assertThat(json.readTree(r.params()).get("baseRef").asString())
                    .as("a base that is no branch name falls back")
                    .isEqualTo("master");
        });
    }

    @Test
    void aSearchThatIsNoListIsAFailure() {
        ScriptedProcessRunner runner =
                new ScriptedProcessRunner().on(cmd("gh", "search", "prs"), ProcessResult.ok("{\"number\": 7}"));

        assertThat(poller(runner).poll().failures())
                .containsExactly("search: gh search prs did not answer a JSON array");
        assertThat(enqueued).isEmpty();
    }

    @Test
    void theRepositoryComesFromTheGithubUrl() {
        assertThat(PrPoller.Settings.repoOf("https://github.com/netspringio/netspring"))
                .contains("netspringio/netspring");
        assertThat(PrPoller.Settings.repoOf("https://github.com/a/b.git/")).contains("a/b");
        assertThat(PrPoller.Settings.repoOf("https://example.com/a/b")).isEmpty();
        assertThat(PrPoller.Settings.repoOf("https://github.com/a/b/c")).isEmpty();
        assertThat(PrPoller.Settings.repoOf("https://github.com/../b")).isEmpty();
        assertThatThrownBy(() -> new PrPoller.Settings("--repo", WORK)).isInstanceOf(IllegalArgumentException.class);
    }

    static PrSnapshot snapshot(int pr, String head, List<PrNumber> parents) {
        PrNumber number = PrNumber.of(pr);
        CommitSha base = CommitSha.of("0".repeat(40));
        return new PrSnapshot(
                number,
                "PR " + pr,
                "someone",
                "",
                "master",
                CommitSha.of(head),
                base,
                base,
                Instant.EPOCH,
                new PrContext(number, "t", "a", "", "OPEN", "master", base, parents, List.of(), List.of(), List.of()));
    }

    /** A queue that records what is enqueued and answers each with a queued job. */
    JobQueue queue() {
        return (JobQueue) Proxy.newProxyInstance(
                JobQueue.class.getClassLoader(), new Class<?>[] {JobQueue.class}, (proxy, method, args) -> {
                    if (!method.getName().equals("enqueue")) {
                        throw new UnsupportedOperationException(method.getName());
                    }
                    EnqueueRequest request = (EnqueueRequest) args[0];
                    enqueued.add(request);
                    return job(request);
                });
    }

    static Job job(EnqueueRequest request) {
        return new Job(
                JobId.of("01JD000000000000000000000A"),
                request.type(),
                request.prNumber(),
                Optional.of(request.headSha()),
                request.params(),
                "hash",
                JobStatus.QUEUED,
                request.priority(),
                1,
                Optional.empty(),
                Optional.empty(),
                Optional.empty(),
                Optional.empty(),
                Optional.empty(),
                Optional.empty(),
                OptionalInt.empty(),
                OptionalInt.empty(),
                OptionalInt.empty(),
                Instant.EPOCH,
                Optional.empty(),
                Optional.empty(),
                Optional.empty(),
                OptionalLong.empty(),
                OptionalLong.empty());
    }
}
