package dev.joao.skeptic.overlay.internal.read;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;

import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.overlay.internal.read.ModuleData.Entry;
import dev.joao.skeptic.overlay.internal.read.ModuleData.FindingData;
import dev.joao.skeptic.overlay.internal.read.ModuleData.Meta;
import dev.joao.skeptic.overlay.internal.read.ModuleData.RawQuestion;
import dev.joao.skeptic.overlay.internal.read.ModuleData.SurfaceData;
import dev.joao.skeptic.overlay.read.OverlayEvidence;
import dev.joao.skeptic.overlay.read.OverlaySurface;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/** The parser over the real overlay's shapes (overlay format §1.3): what it reads, resolves, cuts and drops. */
class OverlayParserTest {
    private static final String SCOPE = "polymon/handlers/";

    private final OverlayParser parser = new OverlayParser(100, 50);
    private final List<String> problems = new ArrayList<>();

    private static byte[] bytes(String s) {
        return s.getBytes(StandardCharsets.UTF_8);
    }

    private static OverlayEvidence at(String file, int line, int end) {
        return new OverlayEvidence(RepoPath.of(file), line, end);
    }

    // --- meta.json

    @Test
    void metaReadsStatusScopeAndQuestions() {
        Meta meta = parser.meta(bytes("""
                {"sourceHash": "0000000000", "reviewedAt": "2020-01-01",
                 "scope": {"path": "polymon/handlers", "granularity": "directory", "includes": ["**/*.java"]},
                 "status": {"state": "reviewed", "sourceHash": "ABCDEF1234", "lastReviewedAt": "2026-12-01T10:00:00Z",
                            "lastReviewedBy": "pass-3", "needsReview": false},
                 "entryPoints": {"how?": ["a/B.java", "c/"], "why?": ["d/E.java"]}}
                """), problems::add);
        assertThat(meta.sourceHash())
                .as("status, lower case, not the top level")
                .contains("abcdef1234");
        assertThat(meta.reviewedAt()).contains("2026-12-01T10:00:00Z");
        assertThat(meta.reviewedBy()).contains("pass-3");
        assertThat(meta.scopePath()).contains("polymon/handlers");
        assertThat(meta.questions())
                .containsExactly(
                        new RawQuestion("how?", List.of("a/B.java", "c/")),
                        new RawQuestion("why?", List.of("d/E.java")));
        assertThat(problems).isEmpty();
    }

    @Test
    void metaWithoutStatusOrScopeHasNeither() {
        Meta meta = parser.meta(bytes("{\"sourceHash\": \"abcdef1234\", \"lastReviewedAt\": \"x\"}"), problems::add);
        assertThat(meta).isEqualTo(Meta.NONE);
    }

    @Test
    void metaRejectsAHashThatIsNotOne() {
        for (String bad : List.of("abc12", "zzzzzzzzzz", "a".repeat(41))) {
            problems.clear();
            Meta meta = parser.meta(bytes("{\"status\": {\"sourceHash\": \"" + bad + "\"}}"), problems::add);
            assertThat(meta.sourceHash()).as(bad).isEmpty();
            assertThat(problems).containsExactly("status.sourceHash is not a commit hash");
        }
        assertThat(parser.meta(bytes("{\"status\": {\"sourceHash\": \"" + "a".repeat(40) + "\"}}"), problems::add)
                        .sourceHash())
                .isPresent();
        assertThat(parser.meta(bytes("{\"status\": {\"sourceHash\": \"abcdef1\"}}"), problems::add)
                        .sourceHash())
                .contains("abcdef1");
    }

    @Test
    void questionsWithoutTextOrFilesAreDropped() {
        Meta meta = parser.meta(bytes("""
                {"entryPoints": {"": ["a/B.java"], "none?": [], "numbers?": [1, 2], "ok?": ["", "x/Y.java", 3]}}
                """), problems::add);
        assertThat(meta.questions()).containsExactly(new RawQuestion("ok?", List.of("x/Y.java")));
        assertThat(problems).containsExactly("3 questions without text or files are ignored");
    }

    @Test
    void questionFilesAreBoundPerFile() {
        OverlayParser small = new OverlayParser(2, 50);
        Meta meta = small.meta(bytes("{\"entryPoints\": {\"a?\": [\"x\", \"y\"], \"b?\": [\"z\"]}}"), problems::add);
        assertThat(meta.questions()).containsExactly(new RawQuestion("a?", List.of("x", "y")));
        assertThat(problems)
                .containsExactly(
                        "1 questions without text or files are ignored",
                        "1 question files past the limit of 2 are ignored");
    }

    // --- global-index.yaml

    @Test
    void globalIndexGivesItsQuestionsOnly() {
        List<RawQuestion> questions = parser.globalIndexQuestions(bytes("""
                version: "1"
                entryPoints:
                  "where is the API?":
                    - polymon/GraphQL.java
                    - polymon/schema/
                layers:
                  api: [polymon/rest]
                modules:
                  handlers: {ai: "polymon/handlers/.ai"}
                """), problems::add);
        assertThat(questions)
                .containsExactly(
                        new RawQuestion("where is the API?", List.of("polymon/GraphQL.java", "polymon/schema/")));
        assertThat(parser.globalIndexQuestions(bytes("layers: {}\n"), problems::add))
                .isEmpty();
        assertThatThrownBy(() -> parser.globalIndexQuestions(bytes("- a\n- b\n"), problems::add))
                .isInstanceOf(OverlayParser.MalformedFileException.class)
                .hasMessage("the top level is not an object");
    }

    // --- index.json

    @Test
    void indexEntriesHaveANameKindAndFileAgainstTheScope() {
        List<Entry> entries = parser.index(bytes("""
                {"$schema": "x", "scopePath": "polymon/handlers", "symbols": [
                  {"name": "svc.FooService.bar", "kind": "method", "file": "graphql/FooService.java",
                   "visibility": "public", "contract": "Bars.", "logic": "Calls baz.", "tags": ["x"]},
                  {"name": "FooService", "kind": "class", "file": "/common/FooService.java"},
                  {"name": "useThing", "kind": "hook", "file": "./ui/thing.ts"},
                  {"name": "Bad", "kind": "class", "file": "../out/Bad.java"},
                  {"kind": "method", "contract": "no name"},
                  "not an object"
                ], "fileOverviews": {"graphql/": "prose"}}
                """), SCOPE, problems::add);
        assertThat(entries)
                .extracting(Entry::raw, Entry::kind, Entry::file, Entry::contract, Entry::logic)
                .containsExactly(
                        tuple(
                                "svc.FooService.bar",
                                "method",
                                Optional.of(RepoPath.of("polymon/handlers/graphql/FooService.java")),
                                Optional.of("Bars."),
                                Optional.of("Calls baz.")),
                        tuple(
                                "FooService",
                                "class",
                                Optional.of(RepoPath.of("common/FooService.java")),
                                Optional.empty(),
                                Optional.empty()),
                        tuple(
                                "useThing",
                                "hook",
                                Optional.of(RepoPath.of("polymon/handlers/ui/thing.ts")),
                                Optional.empty(),
                                Optional.empty()),
                        tuple("Bad", "class", Optional.empty(), Optional.empty(), Optional.empty()));
        assertThat(entries.getFirst().name()).contains(new EntryName(List.of("FooService"), "bar"));
        assertThat(entries.get(2).name()).as("not Java").isEmpty();
        assertThat(problems).containsExactly("2 symbol entries without a name are ignored");
    }

    @Test
    void anEntryWithoutAKindIsListedButNotJoinable() {
        List<Entry> entries = parser.index(bytes("{\"symbols\": [{\"name\": \"A.b\"}]}"), "", problems::add);
        assertThat(entries).singleElement().satisfies(e -> {
            assertThat(e.kind()).isEmpty();
            assertThat(e.name()).isEmpty();
        });
    }

    @Test
    void flagsHaveANoteATimeAndTheEvidenceTheNoteCites() {
        List<Entry> entries = parser.index(bytes("""
                {"symbols": [{"name": "A.b", "kind": "method", "flags": [
                  {"note": "rewrites parent, graphql/A.java:207", "at": "2026-12-01T00:00:00Z"},
                  {"note": "no evidence here"},
                  "a bare note, graphql/A.java:9",
                  {"at": "2026-12-01T00:00:00Z"},
                  ""
                ]}]}
                """), SCOPE, problems::add);
        assertThat(entries.getFirst().flags())
                .extracting(f -> f.note(), f -> f.evidence(), f -> f.location(), f -> f.at())
                .containsExactly(
                        tuple(
                                "rewrites parent, graphql/A.java:207",
                                "polymon/handlers/graphql/A.java:207",
                                Optional.of(at("polymon/handlers/graphql/A.java", 207, 207)),
                                Optional.of("2026-12-01T00:00:00Z")),
                        tuple("no evidence here", "", Optional.empty(), Optional.empty()),
                        tuple(
                                "a bare note, graphql/A.java:9",
                                "polymon/handlers/graphql/A.java:9",
                                Optional.of(at("polymon/handlers/graphql/A.java", 9, 9)),
                                Optional.empty()));
    }

    @Test
    void noteTextIsCutToTheParsersLimit() {
        List<Entry> entries = parser.index(
                bytes("{\"symbols\": [{\"name\": \"a\", \"contract\": \"" + "y".repeat(80) + "\"}]}"),
                "",
                problems::add);
        assertThat(entries.getFirst().contract().orElseThrow()).hasSize(50).endsWith(Text.CUT_MARK);
    }

    @Test
    void flagsAreBoundPerFileAndTheCutIsReported() {
        OverlayParser small = new OverlayParser(2, 50);
        List<Entry> entries = small.index(bytes("""
                        {"symbols": [{"name": "a.B", "flags": ["one", "two"]},
                                     {"name": "a.C", "flags": ["three", "four"]}]}
                        """), "", problems::add);

        assertThat(entries).extracting(e -> e.flags().size()).containsExactly(2, 0);
        assertThat(problems).containsExactly("2 flags past the limit of 2 are ignored");
    }

    @Test
    void entriesPastTheLimitAreCounted() {
        OverlayParser small = new OverlayParser(1, 50);
        List<Entry> entries = small.index(
                bytes("{\"symbols\": [{\"name\": \"a\"}, {\"name\": \"b\"}, {\"name\": \"c\"}]}"), "", problems::add);
        assertThat(entries).extracting(Entry::raw).containsExactly("a");
        assertThat(problems).containsExactly("2 symbol entries past the limit of 1 are ignored");
    }

    @Test
    void anIndexThatIsNotAnObjectIsMalformed() {
        assertThatThrownBy(() -> parser.index(bytes("[]"), "", problems::add))
                .isInstanceOf(OverlayParser.MalformedFileException.class)
                .hasMessage("the top level is not an object");
        assertThatThrownBy(() -> parser.index(bytes("{\"symbols\": [}"), "", problems::add))
                .isInstanceOf(OverlayParser.MalformedFileException.class)
                .hasMessage("not valid JSON (line 1)");
        assertThat(parser.index(bytes("{\"entries\": []}"), "", problems::add)).isEmpty();
    }

    // --- findings.json

    @Test
    void findingsReadEvidenceStringsAndTheirOwnSourceHash() {
        List<FindingData> findings = parser.findings(bytes("""
                {"findings": [
                  {"id": "F-a0181d", "seq": 1, "kind": "bug", "severity": "medium", "status": "fixed",
                   "summary": "Catches the wrong exception.", "detail": "long", "ticket": "",
                   "evidence": ["rest/A.java:695", "rest/A.java:790-796", "/polymon/model/B.java:12",
                                "./rest/C.java:3", "no-line.java", "rest/A.java:9-8", "rest/A.java:0", "rest/A.java:x",
                                "rest/A.java:1-", "../out/D.java:4", 12],
                   "sourceHash": "517C5423D0", "at": "2026-10-05T09:00:49Z", "context": {"pass": "p"},
                   "history": []},
                  {"id": "F-2", "summary": "No status, no hash.", "sourceHash": "nope"},
                  {"id": "F-3"},
                  {"summary": "no id"}
                ]}
                """), SCOPE, problems::add);
        assertThat(findings).hasSize(2);
        FindingData first = findings.getFirst();
        assertThat(first.id()).isEqualTo("F-a0181d");
        assertThat(first.status()).isEqualTo("fixed");
        assertThat(first.kind()).contains("bug");
        assertThat(first.severity()).contains("medium");
        assertThat(first.summary()).isEqualTo("Catches the wrong exception.");
        assertThat(first.sourceHash()).contains("517c5423d0");
        assertThat(first.evidence())
                .containsExactly(
                        at("polymon/handlers/rest/A.java", 695, 695),
                        at("polymon/handlers/rest/A.java", 790, 796),
                        at("polymon/model/B.java", 12, 12),
                        at("polymon/handlers/rest/C.java", 3, 3));
        FindingData second = findings.get(1);
        assertThat(second.status()).isEqualTo("reported");
        assertThat(second.sourceHash()).isEmpty();
        assertThat(second.kind()).isEmpty();
        assertThat(problems)
                .containsExactly(
                        "2 findings without an id or summary are ignored",
                        "7 evidence items that are not file:line are ignored: F-a0181d, F-a0181d, F-a0181d, F-a0181d,"
                                + " F-a0181d, …");
    }

    @Test
    void findingEvidenceOfTheRootModuleIsRepositoryRelative() {
        assertThat(OverlayParser.findingEvidence("", "a/B.java:3")).contains(at("a/B.java", 3, 3));
        assertThat(OverlayParser.findingEvidence("", "/a/B.java:3")).contains(at("a/B.java", 3, 3));
        assertThat(OverlayParser.findingEvidence("", ":3")).isEmpty();
        assertThat(OverlayParser.findingEvidence("", "a/B.java:1234567890"))
                .as("ten digits")
                .isEmpty();
        assertThat(OverlayParser.findingEvidence("", "a/B.java:123456789"))
                .contains(at("a/B.java", 123456789, 123456789));
        assertThat(OverlayParser.findingEvidence("", "a:b/C.java:4"))
                .as("the last colon")
                .contains(at("a:b/C.java", 4, 4));
        assertThat(OverlayParser.findingEvidence("", "a/B.java:4-4")).contains(at("a/B.java", 4, 4));
        assertThat(OverlayParser.findingEvidence("", "a/B.java:-4")).isEmpty();
    }

    @Test
    void evidenceIsBoundPerFileAndTheCutIsReported() {
        OverlayParser small = new OverlayParser(2, 50);
        List<FindingData> findings = small.findings(bytes("""
                        {"findings": [{"id": "F1", "summary": "S", "evidence": ["a/B.java:1", "a/B.java:2"]},
                                      {"id": "F2", "summary": "T", "evidence": ["a/B.java:3"]}]}
                        """), "", problems::add);

        assertThat(findings).extracting(f -> f.evidence().size()).containsExactly(2, 0);
        assertThat(problems).containsExactly("1 evidence locations past the limit of 2 are ignored");
    }

    // --- surfaces.json

    @Test
    void surfacesAreReadFromEntries() {
        List<SurfaceData> surfaces = parser.surfaces(bytes("""
                {"generated": true, "sourceHash": "x", "scopePath": "polymon/handlers", "entries": [
                  {"kind": "route", "name": "ANY /public/**", "file": "rest/P.java", "line": 33, "detail": "dispatch"},
                  {"kind": "route", "name": "delete public/scim/{id}", "file": "rest/S.java", "line": 257},
                  {"kind": "route", "name": "/bare", "file": "/common/R.java", "line": 2},
                  {"kind": "gql-field", "name": "Mutation.addX", "file": "schema/s.graphqls", "line": 4},
                  {"kind": "gql-type", "name": "Experiment", "file": "schema/s.graphqls", "line": 9},
                  {"kind": "gql-field", "name": "NoDot", "file": "schema/s.graphqls", "line": 5},
                  {"kind": "gql-field", "name": "Trailing.", "file": "schema/s.graphqls", "line": 5},
                  {"kind": "gql-field", "name": ".lead", "file": "schema/s.graphqls", "line": 5},
                  {"kind": "route", "name": "GET /x", "file": "rest/P.java", "line": 0},
                  {"kind": "route", "name": "GET /x", "line": 3},
                  {"kind": "route", "file": "rest/P.java", "line": 3},
                  {"name": "GET /x", "file": "rest/P.java", "line": 3},
                  {"kind": "flag", "name": "fake", "file": "rest/P.java", "line": 3}
                ], "surfaces": [{"kind": "route", "name": "GET /old", "file": "rest/P.java", "line": 1}]}
                """), "polymon/handlers", SCOPE, problems::add);
        assertThat(surfaces)
                .extracting(SurfaceData::kind, SurfaceData::label, SurfaceData::file, SurfaceData::line)
                .containsExactly(
                        tuple("route", "ANY /public/**", RepoPath.of("polymon/handlers/rest/P.java"), 33),
                        tuple("route", "DELETE public/scim/{id}", RepoPath.of("polymon/handlers/rest/S.java"), 257),
                        tuple("route", "/bare", RepoPath.of("common/R.java"), 2),
                        tuple("gql-field", "Mutation.addX", RepoPath.of("polymon/handlers/schema/s.graphqls"), 4),
                        tuple("gql-type", "Experiment", RepoPath.of("polymon/handlers/schema/s.graphqls"), 9));
        assertThat(surfaces.get(1).typed())
                .contains(new OverlaySurface.Route(
                        "polymon/handlers",
                        Optional.of("DELETE"),
                        "public/scim/{id}",
                        RepoPath.of("polymon/handlers/rest/S.java"),
                        257));
        assertThat(surfaces.get(2).typed())
                .contains(new OverlaySurface.Route(
                        "polymon/handlers", Optional.empty(), "/bare", RepoPath.of("common/R.java"), 2));
        assertThat(surfaces.get(3).typed())
                .contains(new OverlaySurface.GqlField(
                        "polymon/handlers", "Mutation", "addX", RepoPath.of("polymon/handlers/schema/s.graphqls"), 4));
        assertThat(surfaces.get(4).typed()).isEmpty();
        assertThat(problems)
                .containsExactly(
                        "1 surfaces of an unknown kind are ignored: flag",
                        "7 surfaces without a kind, name, file or line are ignored");
    }

    // --- deps.json

    @Test
    void dependenciesAreTheOutboundModules() {
        List<String> deps = parser.dependencies(bytes("""
                {"scopePath": "polymon/handlers", "outbound": [
                  {"target": "polymon/model/dao", "targetAi": "polymon/model/.ai", "type": "import"},
                  {"target": "polymon/model/other", "targetAi": "polymon/model/.ai/"},
                  {"target": "whole", "targetAi": ".ai"},
                  {"target": "libs/x"},
                  {"targetAi": "odd/place"}, {"module": "libraries", "type": "project-reference"},
                  {"type": "import"}
                ], "inbound": [{"source": "polymon", "sourceAi": "polymon/.ai"}],
                   "internal": [{"from": "a", "to": "b"}]}
                """), problems::add);
        assertThat(deps).containsExactly("polymon/model", ".", "libs/x", "odd/place", "libraries");
        assertThat(problems).containsExactly("1 dependencies without a target are ignored");
    }

    @Test
    void dependenciesPastTheLimitAreDropped() {
        OverlayParser small = new OverlayParser(1, 50);
        List<String> deps =
                small.dependencies(bytes("{\"outbound\": [{\"target\": \"a\"}, {\"target\": \"b\"}]}"), problems::add);
        assertThat(deps).containsExactly("a");
        assertThat(problems).containsExactly("1 dependencies past the limit of 1 are ignored");
    }
}
