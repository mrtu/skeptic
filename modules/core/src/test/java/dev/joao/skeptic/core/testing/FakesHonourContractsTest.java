package dev.joao.skeptic.core.testing;

import dev.joao.skeptic.core.code.CodeFacts;
import dev.joao.skeptic.core.code.Confidence;
import dev.joao.skeptic.core.code.EntryPointKind;
import dev.joao.skeptic.core.code.ReferenceFact;
import dev.joao.skeptic.core.code.ReferenceKind;
import dev.joao.skeptic.core.code.SymbolKind;
import dev.joao.skeptic.core.git.DiffSource;
import dev.joao.skeptic.core.git.GitObjects;
import dev.joao.skeptic.core.id.UlidGenerator;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.pr.PrSnapshots;
import dev.joao.skeptic.core.process.ProcessResult;
import dev.joao.skeptic.core.process.ProcessRunner;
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
    class InMemoryFindingsContract extends SubmissionSinkContract {
        @Override
        protected Findings create(GitObjects git, DiffSource diffs) {
            var store = new InMemoryFindings(git, diffs, new UlidGenerator(new MutableClock(), new Random(7)));
            return new Findings(store, store);
        }
    }

    @Nested
    class ScriptedProcessRunnerContract extends ProcessRunnerContract {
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
                    .on(
                            ScriptedProcessRunner.cmd("cat"),
                            spec -> new ProcessResult(
                                    0, spec.stdin().orElse(new byte[0]), new byte[0], Duration.ZERO, false))
                    .on(
                            ScriptedProcessRunner.cmd("sleep"),
                            spec -> new ProcessResult(143, new byte[0], new byte[0], spec.timeout(), true));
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
                            HELLO_INIT,
                            ReferenceKind.CONSTRUCTOR_CALL,
                            RepoPath.of(app),
                            5,
                            21,
                            Confidence.RESOLVED))
                    .reference(new ReferenceFact(
                            MAIN, GREET, ReferenceKind.CALL, RepoPath.of(app), 6, 9, Confidence.RESOLVED))
                    .reference(new ReferenceFact(
                            LAMBDA,
                            HELLO_INIT,
                            ReferenceKind.CONSTRUCTOR_CALL,
                            RepoPath.of(app),
                            7,
                            28,
                            Confidence.RESOLVED))
                    .reference(new ReferenceFact(
                            LAMBDA, HELLO_GREET, ReferenceKind.CALL, RepoPath.of(app), 7, 40, Confidence.RESOLVED))
                    .call(HELLO_GREET.value(), HELPER.value(), hello, 6)
                    .override(HELLO_GREET.value(), GREET.value())
                    .entryPoint(MAIN.value(), EntryPointKind.MAIN, "Main App");
            return facts;
        }
    }
}
