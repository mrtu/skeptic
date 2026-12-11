package dev.joao.skeptic.core.testing;

import dev.joao.skeptic.core.code.CodeFacts;
import dev.joao.skeptic.core.code.Confidence;
import dev.joao.skeptic.core.code.EntryPointKind;
import dev.joao.skeptic.core.code.ReferenceFact;
import dev.joao.skeptic.core.code.ReferenceKind;
import dev.joao.skeptic.core.code.SymbolKind;
import dev.joao.skeptic.core.finding.AskScope;
import dev.joao.skeptic.core.finding.AskSink;
import dev.joao.skeptic.core.git.DiffSource;
import dev.joao.skeptic.core.git.GitObjects;
import dev.joao.skeptic.core.id.UlidGenerator;
import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.FindingKey;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.pr.PrSnapshots;
import dev.joao.skeptic.core.process.ProcessResult;
import dev.joao.skeptic.core.process.ProcessRunner;
import dev.joao.skeptic.core.review.RebaseVerdicts;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;
import java.util.Random;
import org.junit.jupiter.api.Nested;

/** Each fake passes the same contract suite as the real implementation will. */
class FakesHonourContractsTest {
    @Nested
    class InMemoryGitContract extends GitContract {
        @Override
        protected Built build(RepoSpec spec) {
            InMemoryGit git = InMemoryGit.of(spec);
            return new Built(git, git, git, git.shas());
        }
    }

    @Nested
    class InMemoryPrSnapshotsContract extends PrSnapshotsContract {
        @Override
        protected PrSnapshots create() {
            return new InMemoryPrSnapshots();
        }
    }

    @Nested
    class InMemoryRebaseVerdictsContract extends RebaseVerdictsContract {
        @Override
        protected RebaseVerdicts create() {
            return new InMemoryRebaseVerdicts();
        }
    }

    @Nested
    class InMemoryAskSinkContract extends AskSinkContract {
        private final FindingKey open = FindingKey.of("01JF00000000000000000000A1");
        private final FindingKey closed = FindingKey.of("01JF00000000000000000000A2");

        @Override
        protected AskSink create() {
            return new InMemoryAskSink(new UlidGenerator(new MutableClock(), new Random(7))).closed(closed);
        }

        @Override
        protected AskScope openFinding(JobId job) {
            return scope(job, open);
        }

        @Override
        protected AskScope closedFinding(JobId job) {
            return scope(job, closed);
        }

        private static AskScope scope(JobId job, FindingKey finding) {
            return new AskScope(
                    job,
                    PrNumber.of(18315),
                    CommitSha.of("a".repeat(40)),
                    CommitSha.of("b".repeat(40)),
                    finding,
                    "01JF00000000000000000000M1");
        }
    }

    @Nested
    class InMemoryFactsStoreContract extends FactsStoreContract {
        @Override
        protected dev.joao.skeptic.core.facts.FactsStore store() {
            return new InMemoryFactsStore();
        }
    }

    @Nested
    class InMemoryFindingsContract extends SubmissionSinkContract {
        @Override
        protected Findings create(GitObjects git, DiffSource diffs) {
            var store = new InMemoryFindings(git, diffs, new UlidGenerator(new MutableClock(), new Random(7)));
            return new Findings(store, store);
        }

        @Override
        protected void merge(Findings store, dev.joao.skeptic.core.model.FindingKey key) {
            ((InMemoryFindings) store.sink())
                    .merged(
                            key,
                            dev.joao.skeptic.core.finding.FindingOrigin.FILE,
                            dev.joao.skeptic.core.finding.FindingStatus.OPEN);
        }
    }

    @Nested
    class ScriptedProcessRunnerContract extends ProcessRunnerContract {
        @Override
        protected boolean supportsOpenStdin() {
            return false;
        }

        @Override
        protected ProcessRunner runner() {
            return new ScriptedProcessRunner()
                    .on(ScriptedProcessRunner.cmd("printf", "hello"), ProcessResult.ok("hello"))
                    .on(
                            ScriptedProcessRunner.cmd("sh", "-c", "printf out; printf err >&2; exit 3"),
                            new ProcessResult(3, bytes("out"), bytes("err"), Duration.ZERO, false))
                    .on(ScriptedProcessRunner.cmd("pwd"), spec -> ProcessResult.ok(spec.workingDirectory() + "\n"))
                    .on(
                            ScriptedProcessRunner.cmd("sh", "-c", "printf %s \"$SKEPTIC_X\""),
                            spec -> ProcessResult.ok(spec.environment().getOrDefault("SKEPTIC_X", "")))
                    .on(ScriptedProcessRunner.cmd("sh", "-c", "printf %s \"$SKEPTIC_X:$HOME\""), spec -> {
                        String x = spec.environment().getOrDefault("SKEPTIC_X", "");
                        String path = spec.inheritEnvironment()
                                ? System.getenv("HOME")
                                : spec.environment().getOrDefault("HOME", "");
                        return ProcessResult.ok(x + ":" + (path == null ? "" : path));
                    })
                    .on(
                            ScriptedProcessRunner.cmd("cat"),
                            spec -> new ProcessResult(
                                    0, spec.stdin().orElse(new byte[0]), new byte[0], Duration.ZERO, false))
                    .on(
                            ScriptedProcessRunner.cmd("sleep"),
                            spec -> new ProcessResult(143, new byte[0], new byte[0], spec.timeout(), true))
                    .on(ScriptedProcessRunner.cmd("printf", "file output"), ProcessResult.ok("file output"));
        }

        private static byte[] bytes(String s) {
            return s.getBytes(StandardCharsets.UTF_8);
        }
    }

    /** The hand-built equivalent of what the index must extract from {@link CodeFactsContract#SOURCES}. */
    @Nested
    class InMemoryCodeFactsContract extends CodeFactsContract {
        @Override
        protected CodeFacts index(CommitSha commit, Map<String, String> sources) {
            InMemoryCodeFacts facts = new InMemoryCodeFacts();
            String hello = "core/src/Hello.java";
            String app = "app/App.java";
            facts.at(commit)
                    .iface(GREETER_ID.value(), "core/src/Greeter.java", 3, 5)
                    .method(GREET.value(), "core/src/Greeter.java", 4, 4)
                    .type(HELLO_ID.value(), hello, 3, 12)
                    .method(HELLO_GREET.value(), hello, 4, 7)
                    .method(HELPER.value(), hello, 9, 11)
                    .type(APP_ID.value(), app, 3, 10)
                    .method(MAIN.value(), app, 4, 9)
                    .symbol(SymbolKind.LAMBDA, LAMBDA.value(), app, 7, 7)
                    .reference(new ReferenceFact(
                            MAIN,
                            LAMBDA,
                            ReferenceKind.CONTAINS_LAMBDA,
                            RepoPath.of(app),
                            7,
                            24,
                            7,
                            26,
                            Confidence.RESOLVED))
                    .reference(new ReferenceFact(
                            MAIN,
                            HELLO_INIT,
                            ReferenceKind.CONSTRUCTOR_CALL,
                            RepoPath.of(app),
                            5,
                            21,
                            5,
                            31,
                            Confidence.RESOLVED))
                    .reference(new ReferenceFact(
                            MAIN, GREET, ReferenceKind.CALL, RepoPath.of(app), 6, 9, 6, 19, Confidence.RESOLVED))
                    .reference(new ReferenceFact(
                            LAMBDA,
                            HELLO_INIT,
                            ReferenceKind.CONSTRUCTOR_CALL,
                            RepoPath.of(app),
                            7,
                            28,
                            7,
                            38,
                            Confidence.RESOLVED))
                    .reference(new ReferenceFact(
                            LAMBDA,
                            HELLO_GREET,
                            ReferenceKind.CALL,
                            RepoPath.of(app),
                            7,
                            40,
                            7,
                            50,
                            Confidence.RESOLVED))
                    .call(HELLO_GREET.value(), HELPER.value(), hello, 6)
                    .override(HELLO_GREET.value(), GREET.value())
                    .entryPoint(MAIN.value(), EntryPointKind.MAIN, "Main App");

            // Generic class with nested type
            String generic = "app/Generic.java";
            facts.at(commit)
                    .type(GENERIC_ID.value(), generic, 5, 14)
                    .method(GENERIC_GET.value(), generic, 8, 8)
                    .method(GENERIC_SET.value(), generic, 9, 9)
                    .type(NESTED.value(), generic, 11, 13)
                    .method(NESTED_METHOD.value(), generic, 12, 12);

            // Overload class with method references and unresolved calls
            String overload = "app/Overload.java";
            facts.at(commit)
                    .type(OVERLOAD_ID.value(), overload, 3, 14)
                    .method(PROCESS_STRING.value(), overload, 4, 4)
                    .method(PROCESS_INT.value(), overload, 5, 5)
                    .method(PROCESS_BOTH.value(), overload, 6, 6)
                    .method(CALLER.value(), overload, 8, 14)
                    .call(CALLER.value(), PROCESS_STRING.value(), overload, 9)
                    .call(CALLER.value(), PROCESS_INT.value(), overload, 10)
                    .call(CALLER.value(), PROCESS_BOTH.value(), overload, 11)
                    .methodRef(CALLER.value(), PROCESS_STRING.value(), overload, 12)
                    .reference(new ReferenceFact(
                            CALLER,
                            UNRESOLVED,
                            ReferenceKind.CALL,
                            RepoPath.of(overload),
                            13,
                            12,
                            13,
                            35,
                            Confidence.NAME));

            return facts;
        }
    }
}
