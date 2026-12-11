package dev.joao.skeptic.analyse.signals;

import static dev.joao.skeptic.analyse.signals.Pr.src;
import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.analyse.internal.signals.HttpInLoopDetector;
import dev.joao.skeptic.analyse.internal.signals.QueryInLoopDetector;
import dev.joao.skeptic.core.code.Confidence;
import dev.joao.skeptic.core.code.ReferenceFact;
import dev.joao.skeptic.core.code.ReferenceKind;
import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.model.SymbolId;
import dev.joao.skeptic.core.plan.Signal;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import org.junit.jupiter.api.Test;

/** {@code query-in-loop} and {@code http-in-loop}, which share the lexical loop scan. */
class LoopCallDetectorsTest {
    private static final String PATH = "src/a/Svc.java";
    private static final String RUN = "a.Svc#run(java.util.List)";
    private static final String DAO = "a.dao.ThingDao#get(long)";
    private static final String HTTP = "okhttp3.OkHttpClient#newCall(okhttp3.Request)";

    private static String svc(String... body) {
        String[] lines = new String[body.length + 5];
        lines[0] = "package a;";
        lines[1] = "class Svc {";
        lines[2] = "    void run(java.util.List<Long> ids) {";
        System.arraycopy(body, 0, lines, 3, body.length);
        lines[body.length + 3] = "    }";
        lines[body.length + 4] = "}";
        return src(lines);
    }

    /** A PR changing {@code run}, indexed at both sides, with one call at the head. */
    private static Pr pr(
            String[] baseBody, String[] headBody, String target, int line, int column, ReferenceKind kind) {
        Pr pr = Pr.of(Map.of(PATH, svc(baseBody)), Map.of(PATH, svc(headBody)));
        pr.base()
                .symbol(Pr.type("a.Svc", PATH, 2, baseBody.length + 5))
                .symbol(Pr.method(RUN, PATH, 3, baseBody.length + 4, "void run(List<Long> ids)"));
        pr.head()
                .symbol(Pr.type("a.Svc", PATH, 2, headBody.length + 5))
                .symbol(Pr.method(RUN, PATH, 3, headBody.length + 4, "void run(List<Long> ids)"))
                .reference(new ReferenceFact(
                        SymbolId.of(RUN),
                        SymbolId.of(target),
                        kind,
                        RepoPath.of(PATH),
                        line,
                        column,
                        line,
                        column + 3,
                        Confidence.RESOLVED));
        return pr;
    }

    private static final String[] LOOP_LOG = {"        for (Long id : ids) {", "            log(id);", "        }"};
    private static final String[] LOOP_DAO = {"        for (Long id : ids) {", "            dao.get(id);", "        }"};

    @Test
    void anAddedDaoCallInAForLoopIsAQueryInLoop() {
        List<Signal> signals =
                pr(LOOP_LOG, LOOP_DAO, DAO, 5, 17, ReferenceKind.CALL).signals(new QueryInLoopDetector());

        assertThat(signals).singleElement().satisfies(s -> {
            assertThat(s.kind()).isEqualTo("query-in-loop");
            assertThat(s.symbol()).isEqualTo(Optional.of(SymbolId.of(RUN)));
            assertThat(s.line()).isEqualTo(OptionalInt.of(5));
            assertThat(s.message())
                    .contains("\"ThingDao#get\"")
                    .contains("for loop (line 4)")
                    .contains("heuristic");
        });
    }

    @Test
    void aLoopAddedAroundAnExistingCallCounts() {
        String[] before = {"        dao.get(1L);"};
        // The call's line is kept as it was, so only the loop's header is added
        String[] after = {"        while (more()) {", "        dao.get(1L);", "        }"};

        assertThat(pr(before, after, DAO, 5, 13, ReferenceKind.CALL).signals(new QueryInLoopDetector()))
                .singleElement()
                .satisfies(s -> assertThat(s.message()).contains("while loop (line 4)"));
    }

    @Test
    void aMethodReferenceInForEachIsInALoop() {
        String[] after = {"        ids.forEach(dao::get);"};

        assertThat(pr(new String[] {"        log(ids);"}, after, DAO, 4, 21, ReferenceKind.METHOD_REF)
                        .signals(new QueryInLoopDetector()))
                .singleElement()
                .satisfies(s -> assertThat(s.message()).contains(".forEach(...)"));
    }

    @Test
    void aCallAfterTheLoopIsNotInIt() {
        String[] before = {"        for (Long id : ids) {", "            log(id);", "        }"};
        String[] after = {"        for (Long id : ids) {", "            log(id);", "        }", "        dao.get(1L);"};

        assertThat(pr(before, after, DAO, 7, 13, ReferenceKind.CALL).signals(new QueryInLoopDetector()))
                .isEmpty();
    }

    @Test
    void aCallAndLoopTheDiffDidNotWriteAreNotASignal() {
        String[] before = {
            "        for (Long id : ids) {", "            dao.get(id);", "        }", "        int a = 1;"
        };
        String[] after = {"        for (Long id : ids) {", "            dao.get(id);", "        }", "        int a = 2;"
        };

        assertThat(pr(before, after, DAO, 5, 17, ReferenceKind.CALL).signals(new QueryInLoopDetector()))
                .isEmpty();
    }

    @Test
    void aLoopInACommentIsNotALoop() {
        String[] after = {"        // for (Long id : ids) {", "            dao.get(1L);", "        // }"};

        assertThat(pr(new String[] {"        log(ids);"}, after, DAO, 5, 17, ReferenceKind.CALL)
                        .signals(new QueryInLoopDetector()))
                .isEmpty();
    }

    @Test
    void anHttpCallInALoopIsHttpInLoopAndNotAQuery() {
        String[] after = {"        for (Long id : ids) {", "            client.newCall(request(id));", "        }"};
        Pr pr = pr(LOOP_LOG, after, HTTP, 5, 20, ReferenceKind.CALL);

        assertThat(pr.signals(new HttpInLoopDetector())).singleElement().satisfies(s -> {
            assertThat(s.kind()).isEqualTo("http-in-loop");
            assertThat(s.message()).contains("\"OkHttpClient#newCall\"").contains("HTTP request");
        });
        assertThat(pr.signals(new QueryInLoopDetector())).isEmpty();
    }

    @Test
    void aQueryInALoopIsNotHttp() {
        assertThat(pr(LOOP_LOG, LOOP_DAO, DAO, 5, 17, ReferenceKind.CALL).signals(new HttpInLoopDetector()))
                .isEmpty();
    }

    @Test
    void withoutTheHeadIndexBothAreSkippedNotEmpty() {
        Pr pr = Pr.of(Map.of(PATH, svc(LOOP_LOG)), Map.of(PATH, svc(LOOP_DAO)));

        for (SignalDetector detector : List.<SignalDetector>of(new QueryInLoopDetector(), new HttpInLoopDetector())) {
            DetectorOutcome outcome = pr.run(detector).outcome(detector.kind()).orElseThrow();
            assertThat(outcome.status()).isEqualTo(DetectorOutcome.Status.SKIPPED);
            assertThat(outcome.notes()).singleElement().asString().contains("head is not indexed (NOT_INDEXED)");
        }
    }
}
