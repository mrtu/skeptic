package dev.joao.skeptic.overlay.internal.read;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;

import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.overlay.internal.read.ModuleData.Decl;
import dev.joao.skeptic.overlay.internal.read.ModuleData.Entry;
import dev.joao.skeptic.overlay.internal.read.ModuleData.FindingData;
import dev.joao.skeptic.overlay.internal.read.ModuleData.SurfaceData;
import dev.joao.skeptic.overlay.read.OverlayEvidence;
import dev.joao.skeptic.overlay.read.OverlaySurface;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/** The parser's tolerance: other spellings, other shapes, unknown keys, and entries it must drop. */
class OverlayParserTest {
    private final OverlayParser parser = new OverlayParser(100, 50);
    private final List<String> problems = new ArrayList<>();

    private static byte[] bytes(String s) {
        return s.getBytes(StandardCharsets.UTF_8);
    }

    // --- global-index.yaml

    @Test
    void globalIndexAsAListWithScopeSpellings() {
        List<Decl> decls = parser.globalIndex(bytes("""
                        modules:
                          - name: a
                            scope: ./a
                          - module: b
                            scopes: [b/x/, b/y]
                            dir: b
                          - id: c
                            path: c/
                            unknown: {nested: [1, 2]}
                        """), 10, problems::add);
        assertThat(decls)
                .extracting(Decl::name, Decl::scopes, Decl::dir)
                .containsExactly(
                        tuple("a", List.of("a/"), "a"),
                        tuple("b", List.of("b/x/", "b/y/"), "b"),
                        tuple("c", List.of("c/"), "c"));
        assertThat(problems).isEmpty();
    }

    @Test
    void globalIndexAsAMapKeyedByName() {
        List<Decl> decls = parser.globalIndex(bytes("""
                        modules:
                          a: a/
                          b:
                            scopePath: b/
                        """), 10, problems::add);
        assertThat(decls).extracting(Decl::name, Decl::dir).containsExactly(tuple("a", "a"), tuple("b", "b"));
    }

    @Test
    void globalIndexDropsDuplicatesNamelessModulesAndModulesPastTheLimit() {
        List<Decl> decls = parser.globalIndex(bytes("""
                        modules:
                          - name: a
                            scopePath: a/
                          - name: a
                            scopePath: other/
                          - scopePath: nameless/
                          - name: b
                            scopePath: b/
                          - name: c
                            scopePath: c/
                        """), 2, problems::add);
        assertThat(decls).extracting(Decl::name).containsExactly("a", "b");
        assertThat(decls.getFirst().scopes()).containsExactly("a/");
        assertThat(problems)
                .containsExactly(
                        "1 modules without a name are ignored",
                        "1 modules listed twice, only the first of each is kept: a",
                        "1 modules past the limit of 2 are ignored");
    }

    @Test
    void globalIndexWithoutModulesIsMalformed() {
        assertThatThrownBy(() -> parser.globalIndex(bytes("version: 1\n"), 10, problems::add))
                .isInstanceOf(OverlayParser.MalformedFileException.class)
                .hasMessage("no modules list");
        assertThatThrownBy(() -> parser.globalIndex(bytes(""), 10, problems::add))
                .isInstanceOf(OverlayParser.MalformedFileException.class);
        assertThatThrownBy(() -> parser.globalIndex(bytes("modules: [a"), 10, problems::add))
                .isInstanceOf(OverlayParser.MalformedFileException.class)
                .hasMessageStartingWith("not valid YAML");
    }

    // --- index.json

    @Test
    void indexEntriesWithOtherSpellingsAndFlagsAsStrings() {
        List<Entry> entries = parser.index(bytes("""
                        {"symbols": [
                          {"id": "a.B#m", "path": "a/B.java", "contract": "C.", "logic": "L.",
                           "flags": ["Wrong, see a/B.java:12 for why.", {"text": "Also.", "where": "a/B.java:3"},
                                     {"note": "No evidence."}, {"evidence": "a/B.java:1"}, 42]},
                          {"fqn": "a.B", "source": "/abs/B.java"},
                          {"name": "not a symbol!"},
                          "a string",
                          {"symbol": "a.B#n", "contract": ""}
                        ]}
                        """), problems::add);
        assertThat(entries).extracting(Entry::raw).containsExactly("a.B#m", "a.B", "a.B#n");
        Entry m = entries.getFirst();
        assertThat(m.file()).contains(RepoPath.of("a/B.java"));
        assertThat(m.contract()).contains("C.");
        assertThat(m.logic()).contains("L.");
        assertThat(m.flags())
                .extracting(f -> f.note(), f -> f.evidence(), f -> f.location())
                .containsExactly(
                        tuple(
                                "Wrong, see a/B.java:12 for why.",
                                "a/B.java:12",
                                Optional.of(new OverlayEvidence(RepoPath.of("a/B.java"), 12))),
                        tuple("Also.", "a/B.java:3", Optional.of(new OverlayEvidence(RepoPath.of("a/B.java"), 3))),
                        tuple("No evidence.", "", Optional.empty()));
        assertThat(entries.get(1).file()).as("an absolute path is no path").isEmpty();
        assertThat(entries.get(2).contract()).as("empty text is no text").isEmpty();
        assertThat(problems).containsExactly("2 symbol entries without a usable symbol are ignored");
    }

    @Test
    void indexAsAMapKeyedBySymbolOrAsABareList() {
        assertThat(parser.index(bytes("{\"symbols\": {\"a.B#m\": {\"contract\": \"C.\"}}}"), problems::add))
                .extracting(Entry::raw, Entry::contract)
                .containsExactly(tuple("a.B#m", Optional.of("C.")));
        assertThat(parser.index(bytes("[{\"symbol\": \"a.B\"}]"), problems::add))
                .extracting(Entry::raw)
                .containsExactly("a.B");
    }

    @Test
    void noteTextIsCutToTheParsersLimit() {
        List<Entry> entries = parser.index(
                bytes("{\"symbols\": [{\"symbol\": \"a.B\", \"contract\": \"" + "y".repeat(80) + "\"}]}"),
                problems::add);
        assertThat(entries.getFirst().contract().orElseThrow()).hasSize(50).endsWith(Text.CUT_MARK);
    }

    @Test
    void flagsPastTheLimitAreDropped() {
        OverlayParser small = new OverlayParser(2, 50);
        List<Entry> entries = small.index(
                bytes("{\"symbols\": [{\"symbol\": \"a.B\", \"flags\": [\"one\", \"two\", \"three\"]}]}"),
                problems::add);
        assertThat(entries.getFirst().flags()).extracting(f -> f.note()).containsExactly("one", "two");
    }

    @Test
    void flagsAreBoundPerFileAndTheCutIsReported() {
        OverlayParser small = new OverlayParser(2, 50);
        List<Entry> entries = small.index(bytes("""
                        {"symbols": [{"symbol": "a.B", "flags": ["one", "two"]},
                                     {"symbol": "a.C", "flags": ["three", "four"]}]}
                        """), problems::add);

        assertThat(entries).extracting(e -> e.flags().size()).containsExactly(2, 0);
        assertThat(problems).containsExactly("2 flags past the limit of 2 are ignored");
    }

    @Test
    void evidenceIsBoundPerFileAndTheCutIsReported() {
        OverlayParser small = new OverlayParser(2, 50);
        List<FindingData> findings = small.findings(bytes("""
                        {"findings": [{"id": "F1", "summary": "S", "evidence": ["a/B.java:1", "a/B.java:2"]},
                                      {"id": "F2", "summary": "T", "evidence": ["a/B.java:3"]}]}
                        """), problems::add);

        assertThat(findings).extracting(f -> f.evidence().size()).containsExactly(2, 0);
        assertThat(problems).containsExactly("1 evidence locations past the limit of 2 are ignored");
    }

    @Test
    void indexThatIsNotAnObjectOrListIsMalformed() {
        assertThatThrownBy(() -> parser.index(bytes("\"text\""), problems::add))
                .isInstanceOf(OverlayParser.MalformedFileException.class)
                .hasMessage("the top level is not an object");
        assertThatThrownBy(() -> parser.index(bytes("{\"symbols\": [}"), problems::add))
                .isInstanceOf(OverlayParser.MalformedFileException.class)
                .hasMessage("not valid JSON (line 1)");
    }

    // --- meta.json

    @Test
    void metaReadsHashAndReviewDateUnderEitherSpelling() {
        ModuleData.Meta meta = parser.meta(
                bytes("{\"source_hash\": \"ABCDEF1234\", \"reviewed_at\": \"2026-12-01\", \"x\": 1}"), problems::add);
        assertThat(meta.sourceHash()).contains("abcdef1234");
        assertThat(meta.reviewedAt()).contains("2026-12-01");
        assertThat(problems).isEmpty();
    }

    @Test
    void metaRejectsAHashThatIsNotOne() {
        assertThat(parser.meta(bytes("{\"sourceHash\": \"abc\"}"), problems::add)
                        .sourceHash())
                .isEmpty();
        assertThat(parser.meta(bytes("{\"sourceHash\": \"-n HEAD\"}"), problems::add)
                        .sourceHash())
                .isEmpty();
        assertThat(parser.meta(bytes("{\"sourceHash\": \"" + "a".repeat(41) + "\"}"), problems::add)
                        .sourceHash())
                .isEmpty();
        assertThat(problems).hasSize(3).containsOnly("sourceHash is not a commit hash");
        assertThat(parser.meta(bytes("{}"), problems::add)).isEqualTo(ModuleData.Meta.NONE);
        assertThat(parser.meta(bytes("{\"sourceHash\": \"" + "a".repeat(40) + "\"}"), problems::add)
                        .sourceHash())
                .contains("a".repeat(40));
        assertThat(parser.meta(bytes("{\"sourceHash\": \"abcdef1\"}"), problems::add)
                        .sourceHash())
                .contains("abcdef1");
    }

    // --- findings.json

    @Test
    void findingsWithEvidenceInEveryForm() {
        List<FindingData> findings = parser.findings(bytes("""
                        [
                          {"id": "F1", "title": "T1", "evidence": ["a/B.java:4", {"path": "a/C.java", "line": 9}, {"file": "a/D.java", "line": 0}]},
                          {"id": "F2", "summary": "T2", "file": "a/E.java", "line": 2, "state": "fixed", "category": "bug"},
                          {"id": "F3"},
                          {"summary": "no id"}
                        ]
                        """), problems::add);
        assertThat(findings).extracting(FindingData::id).containsExactly("F1", "F2");
        assertThat(findings.getFirst().evidence())
                .containsExactly(
                        new OverlayEvidence(RepoPath.of("a/B.java"), 4),
                        new OverlayEvidence(RepoPath.of("a/C.java"), 9));
        assertThat(findings.getFirst().status()).as("the default status").isEqualTo("reported");
        assertThat(findings.get(1).evidence()).containsExactly(new OverlayEvidence(RepoPath.of("a/E.java"), 2));
        assertThat(findings.get(1).status()).isEqualTo("fixed");
        assertThat(findings.get(1).kind()).contains("bug");
        assertThat(problems).containsExactly("2 findings without an id or summary are ignored");
    }

    // --- surfaces.json

    @Test
    void surfacesInEveryForm() {
        List<SurfaceData> surfaces = parser.surfaces(bytes("""
                        {"surfaces": [
                           {"kind": "route", "name": "post /api/a", "file": "a/A.java", "line": 3},
                           {"kind": "route", "name": "/api/b", "file": "a/A.java", "line": 4},
                           {"kind": "route", "method": "get", "route": "/api/c", "file": "a/A.java", "line": 5},
                           {"kind": "route", "file": "a/A.java", "line": 6},
                           {"kind": "gql-field", "name": "Query.x", "schemaFile": "s.graphqls", "line": 1},
                           {"kind": "gql-field", "parent": "Query", "fieldName": "y", "file": "s.graphqls", "line": 2},
                           {"kind": "gql-field", "name": "noDot", "file": "s.graphqls", "line": 3},
                           {"kind": "gql-type", "type": "Thing", "file": "s.graphqls", "line": 4},
                           {"kind": "gql-type", "file": "s.graphqls", "line": 5},
                           {"kind": "route", "path": "/api/d", "file": "a/A.java", "line": 0},
                           {"path": "/api/e", "file": "a/A.java", "line": 1}
                         ],
                         "routes": [{"verb": "DELETE", "path": "/api/f", "file": "a/A.java", "line": 7}],
                         "gqlFields": [{"type": "Mutation", "field": "z", "file": "s.graphqls", "line": 6}],
                         "gqlTypes": [{"name": "Other", "file": "s.graphqls", "line": 7}]}
                        """), "m", problems::add);
        assertThat(surfaces)
                .extracting(SurfaceData::kind, SurfaceData::label, SurfaceData::line)
                .containsExactly(
                        tuple("route", "POST /api/a", 3),
                        tuple("route", "/api/b", 4),
                        tuple("route", "GET /api/c", 5),
                        tuple("gql-field", "Query.x", 1),
                        tuple("gql-field", "Query.y", 2),
                        tuple("gql-type", "Thing", 4),
                        tuple("route", "DELETE /api/f", 7),
                        tuple("gql-field", "Mutation.z", 6),
                        tuple("gql-type", "Other", 7));
        assertThat(surfaces.get(1).typed())
                .contains(new OverlaySurface.Route("m", Optional.empty(), "/api/b", RepoPath.of("a/A.java"), 4));
        assertThat(surfaces.get(4).typed())
                .contains(new OverlaySurface.GqlField("m", "Query", "y", RepoPath.of("s.graphqls"), 2));
        assertThat(surfaces.get(5).typed()).isEmpty();
        assertThat(problems).containsExactly("5 surfaces without a kind, file, line or name are ignored");
    }

    // --- deps.json

    @Test
    void dependenciesAsNamesOrObjectsWithoutDuplicates() {
        assertThat(parser.dependencies(
                        bytes("{\"dependencies\": [\"a\", {\"module\": \"b\"}, {\"name\": \"c\"}, \"a\", {}, 3]}"),
                        problems::add))
                .containsExactly("a", "b", "c");
        assertThat(problems).containsExactly("2 dependencies without a module name are ignored");
        assertThat(parser.dependencies(bytes("{\"deps\": [\"x\"]}"), problems::add))
                .containsExactly("x");
        assertThat(parser.dependencies(bytes("[\"y\"]"), problems::add)).containsExactly("y");
    }

    @Test
    void dependenciesPastTheLimitAreDropped() {
        OverlayParser small = new OverlayParser(1, 50);
        assertThat(small.dependencies(bytes("[\"a\", \"b\", \"c\"]"), problems::add))
                .containsExactly("a");
        assertThat(problems).containsExactly("2 dependencies past the limit of 1 are ignored");
    }

    // --- evidence

    @Test
    void evidenceIsTheFirstFileAndLine() {
        assertThat(OverlayParser.evidence("see a/B.java:12 and c/D.java:3"))
                .contains(new OverlayEvidence(RepoPath.of("a/B.java"), 12));
        assertThat(OverlayParser.evidence("(a/B.java:7)")).contains(new OverlayEvidence(RepoPath.of("a/B.java"), 7));
        assertThat(OverlayParser.evidence("../etc/passwd.txt:0 then a/B.java:2"))
                .contains(new OverlayEvidence(RepoPath.of("a/B.java"), 2));
        assertThat(OverlayParser.evidence("no evidence here: 12")).isEmpty();
        assertThat(OverlayParser.evidence("a/B.java")).isEmpty();
    }
}
