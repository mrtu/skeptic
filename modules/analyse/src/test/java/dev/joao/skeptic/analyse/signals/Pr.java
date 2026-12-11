package dev.joao.skeptic.analyse.signals;

import dev.joao.skeptic.analyse.changes.ChangeAnalyser;
import dev.joao.skeptic.analyse.changes.ChangeSet;
import dev.joao.skeptic.core.code.NamePosition;
import dev.joao.skeptic.core.code.SourceLocation;
import dev.joao.skeptic.core.code.SymbolFact;
import dev.joao.skeptic.core.code.SymbolKind;
import dev.joao.skeptic.core.finding.ReviewScope;
import dev.joao.skeptic.core.git.PrDiff;
import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.LineRange;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.model.SymbolId;
import dev.joao.skeptic.core.plan.Signal;
import dev.joao.skeptic.core.testing.InMemoryCodeFacts;
import dev.joao.skeptic.core.testing.InMemoryGit;
import dev.joao.skeptic.core.testing.RepoSpec;
import dev.joao.skeptic.core.testing.StubCodeIntel;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * A PR for signal tests: a base tree and a head tree in an {@link InMemoryGit}, the index facts of each side written
 * by hand (a side is indexed once {@link #base()} or {@link #head()} is called), and canned call-graph answers.
 */
final class Pr {
    final InMemoryGit git;
    final CommitSha base;
    final CommitSha head;
    final InMemoryCodeFacts facts = new InMemoryCodeFacts();
    final StubCodeIntel intel = new StubCodeIntel();

    private Pr(Map<String, String> baseTree, Map<String, String> headTree) {
        git = InMemoryGit.of(RepoSpec.builder()
                .commit("base", List.of(), baseTree)
                .commit("head", List.of("base"), headTree)
                .build());
        base = git.sha("base");
        head = git.sha("head");
    }

    static Pr of(Map<String, String> baseTree, Map<String, String> headTree) {
        return new Pr(baseTree, headTree);
    }

    /** Lines joined into a file with a final newline. */
    static String src(String... lines) {
        return String.join("\n", lines) + "\n";
    }

    /** The merge-base's facts, marking it indexed. */
    InMemoryCodeFacts.CommitFacts base() {
        return facts.at(base);
    }

    /** The head's facts, marking it indexed. */
    InMemoryCodeFacts.CommitFacts head() {
        return facts.at(head);
    }

    PrDiff diff() {
        return git.diff(base, head);
    }

    ReviewScope scope() {
        return new ReviewScope(new JobId("01JDZQ0000000000000000000A"), new PrNumber(7), base, head, Set.of());
    }

    ChangeSet changes() {
        return new ChangeAnalyser().analyse(scope(), diff(), facts, git);
    }

    /** The report of one detector run alone, with the default rules and weights. */
    SignalReport run(SignalDetector detector) {
        return run(detector, SignalRules.defaults());
    }

    SignalReport run(SignalDetector detector, SignalRules rules) {
        return new SignalRunner(List.of(detector), rules, SignalWeights.defaults())
                .run(scope(), diff(), changes(), git, facts, intel);
    }

    /** The signals of one detector run alone. */
    List<Signal> signals(SignalDetector detector) {
        return run(detector).signals();
    }

    /** A declaration with modifiers and annotations, for the facts. */
    static SymbolFact symbol(
            SymbolKind kind,
            String id,
            String path,
            int start,
            int end,
            Optional<String> enclosing,
            String signature,
            Set<String> modifiers,
            List<String> annotations) {
        SymbolId sid = SymbolId.of(id);
        String name = kind == SymbolKind.CONSTRUCTOR
                ? "<init>"
                : sid.isType()
                        ? sid.simpleName()
                        : sid.simpleName().substring(sid.simpleName().indexOf('#') + 1);
        return new SymbolFact(
                sid,
                kind,
                name,
                signature,
                Optional.empty(),
                new SourceLocation(RepoPath.of(path), LineRange.of(start, end)),
                new NamePosition(start, 1, 2),
                enclosing.map(SymbolId::of),
                modifiers,
                annotations);
    }

    /** A public method declared in a type, with the given readable signature and annotations. */
    static SymbolFact method(String id, String path, int start, int end, String signature, String... annotations) {
        String type = SymbolId.of(id).typeName();
        return symbol(
                SymbolKind.METHOD,
                id,
                path,
                start,
                end,
                Optional.of(type),
                signature,
                Set.of("public"),
                List.of(annotations));
    }

    /** A public class. */
    static SymbolFact type(String id, String path, int start, int end) {
        return symbol(
                SymbolKind.CLASS,
                id,
                path,
                start,
                end,
                Optional.empty(),
                "public class " + SymbolId.of(id).simpleName(),
                Set.of("public"),
                List.of());
    }
}
