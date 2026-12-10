package dev.joao.skeptic.analyse.changes;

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
import dev.joao.skeptic.core.testing.InMemoryCodeFacts;
import dev.joao.skeptic.core.testing.InMemoryGit;
import dev.joao.skeptic.core.testing.RepoSpec;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/** A PR built from a base tree and a head tree, with the index facts of each side written by hand. */
final class Scenario {
    private static final Set<String> MODIFIERS =
            Set.of("public", "protected", "private", "static", "final", "abstract", "synchronized", "default");

    final InMemoryGit git;
    final CommitSha base;
    final CommitSha head;
    final InMemoryCodeFacts facts = new InMemoryCodeFacts();

    private Scenario(Map<String, String> baseTree, Map<String, String> headTree) {
        git = InMemoryGit.of(RepoSpec.builder()
                .commit("base", List.of(), baseTree)
                .commit("head", List.of("base"), headTree)
                .build());
        base = git.sha("base");
        head = git.sha("head");
    }

    static Scenario of(Map<String, String> baseTree, Map<String, String> headTree) {
        return new Scenario(baseTree, headTree);
    }

    /** Lines joined into a file with a final newline. */
    static String src(String... lines) {
        return String.join("\n", lines) + "\n";
    }

    Side base() {
        return new Side(base);
    }

    Side head() {
        return new Side(head);
    }

    PrDiff diff() {
        return git.diff(base, head);
    }

    ReviewScope scope() {
        return new ReviewScope(new JobId("01JDZQ0000000000000000000A"), new PrNumber(7), base, head, Set.of());
    }

    ChangeSet analyse() {
        return analyse(diff());
    }

    /** The analysis of a diff built by hand, for sizes the fake's quadratic diff can't take. */
    ChangeSet analyse(PrDiff diff) {
        return new ChangeAnalyser().analyse(scope(), diff, facts, git);
    }

    /**
     * Writes one side's symbols. The enclosing symbol is the smallest one already written around the new one that
     * can hold it: a type, or for a lambda or anonymous class any declaration.
     */
    final class Side {
        private final CommitSha commit;
        private final List<SymbolFact> written = new ArrayList<>();
        private String path = "";

        Side(CommitSha commit) {
            this.commit = commit;
        }

        Side type(String id, String file, int start, int end) {
            path = file;
            String simple = id.substring(Math.max(id.lastIndexOf('.'), id.lastIndexOf('$')) + 1);
            return add(SymbolKind.CLASS, id, start, end, "public class " + simple);
        }

        Side type(String id, String file, int start, int end, String signature, String... annotations) {
            path = file;
            return add(SymbolKind.CLASS, id, start, end, signature, annotations);
        }

        Side method(String id, int start, int end, String signature, String... annotations) {
            return add(SymbolKind.METHOD, id, start, end, signature, annotations);
        }

        Side constructor(String id, int start, int end, String signature) {
            return add(SymbolKind.CONSTRUCTOR, id, start, end, signature);
        }

        Side field(String id, int start, int end, String signature) {
            return add(SymbolKind.FIELD, id, start, end, signature);
        }

        Side lambda(String id, int start, int end) {
            return add(SymbolKind.LAMBDA, id, start, end, "() ->");
        }

        Side anonymous(String id, int start, int end) {
            return add(SymbolKind.ANONYMOUS_CLASS, id, start, end, "new Object()");
        }

        private Side add(SymbolKind kind, String id, int start, int end, String signature, String... annotations) {
            SymbolId sid = SymbolId.of(id);
            boolean anonymous = kind == SymbolKind.LAMBDA || kind == SymbolKind.ANONYMOUS_CLASS;
            // As the index writes it: a named member or type sits in a type, never in a sibling sharing its line.
            // Of candidates as short, the one written last is the innermost
            Optional<SymbolId> enclosing = written.stream()
                    .filter(s -> s.location().path().value().equals(path)
                            && s.location().lines().contains(start)
                            && s.location().lines().contains(end)
                            && (anonymous || s.kind().isType()))
                    .reduce((a, b) -> b.location().lines().length()
                                    <= a.location().lines().length()
                            ? b
                            : a)
                    .map(SymbolFact::id);
            Set<String> modifiers = new LinkedHashSet<>();
            for (String token : signature.split(" ")) {
                if (!MODIFIERS.contains(token)) {
                    break;
                }
                modifiers.add(token);
            }
            SymbolFact fact = new SymbolFact(
                    sid,
                    kind,
                    name(kind, sid),
                    signature,
                    Optional.empty(),
                    new SourceLocation(RepoPath.of(path), LineRange.of(start, end)),
                    new NamePosition(start, 1, 2),
                    enclosing,
                    modifiers,
                    Arrays.asList(annotations));
            written.add(fact);
            facts.at(commit).symbol(fact);
            return this;
        }

        private static String name(SymbolKind kind, SymbolId id) {
            if (kind == SymbolKind.CONSTRUCTOR) {
                return "<init>";
            }
            if (id.isType()) {
                String type = id.typeName();
                return type.substring(Math.max(type.lastIndexOf('.'), type.lastIndexOf('$')) + 1);
            }
            String member = id.member();
            int paren = member.indexOf('(');
            String name = paren < 0 ? member : member.substring(0, paren);
            int dollar = name.lastIndexOf('$');
            return dollar < 0 ? name : name.substring(dollar + 1);
        }
    }
}
