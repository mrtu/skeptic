package dev.joao.skeptic.analyse.plan;

import static dev.joao.skeptic.analyse.impact.PrFixture.entry;
import static dev.joao.skeptic.analyse.impact.PrFixture.src;

import dev.joao.skeptic.analyse.changes.ChangeKind;
import dev.joao.skeptic.analyse.impact.ImpactAnalyser;
import dev.joao.skeptic.analyse.impact.ImpactReport;
import dev.joao.skeptic.analyse.impact.PrFixture;
import dev.joao.skeptic.analyse.signals.SignalReport;
import dev.joao.skeptic.analyse.signals.SignalWeights;
import dev.joao.skeptic.core.code.CallSite;
import dev.joao.skeptic.core.code.CallerResult;
import dev.joao.skeptic.core.code.Confidence;
import dev.joao.skeptic.core.code.CrossCutting;
import dev.joao.skeptic.core.code.Edge;
import dev.joao.skeptic.core.code.EntryPath;
import dev.joao.skeptic.core.code.EntryPointFact;
import dev.joao.skeptic.core.code.EntryPointKind;
import dev.joao.skeptic.core.code.GraphDiff;
import dev.joao.skeptic.core.code.PathResult;
import dev.joao.skeptic.core.code.ReferenceKind;
import dev.joao.skeptic.core.code.SymbolKind;
import dev.joao.skeptic.core.finding.FindingOrigin;
import dev.joao.skeptic.core.finding.FindingQuery;
import dev.joao.skeptic.core.finding.FindingStatus;
import dev.joao.skeptic.core.finding.FindingSubmission;
import dev.joao.skeptic.core.finding.FindingView;
import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.model.Disposition;
import dev.joao.skeptic.core.model.FindingFileId;
import dev.joao.skeptic.core.model.FindingKey;
import dev.joao.skeptic.core.model.Introduced;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.model.Severity;
import dev.joao.skeptic.core.model.SymbolId;
import dev.joao.skeptic.core.overlay.OverlayNote;
import dev.joao.skeptic.core.overlay.OverlayQuery;
import dev.joao.skeptic.core.plan.Signal;
import dev.joao.skeptic.core.testing.InMemoryOverlay;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Set;

/**
 * The golden fixture PR, "Save experiments per org": sixteen changed symbols across the GraphQL, services, DAO, model
 * and test layers, a migration, a frontend file, a config file and a doc. Two GraphQL mutations share the changed
 * {@code ExperimentService#save}, a REST import reaches the DAO through three unchanged calls, the changed GraphQL
 * wrapper {@code CommonFetchers#sync} wraps 571 fields, the service calls the DAO through an interface (dispatch), and
 * the archive mutation reaches the service by name only.
 */
final class SavePerOrgPr {
    static final String F = "polymon/src/main/java/io/ex/handlers/graphql/ExperimentFetcher.java";
    static final String C = "polymon/src/main/java/io/ex/handlers/graphql/CommonFetchers.java";
    static final String S = "polymon/src/main/java/io/ex/service/ExperimentService.java";
    static final String D = "polymon/src/main/java/io/ex/dao/ExperimentDao.java";
    static final String M = "polymon/src/main/java/io/ex/model/Experiment.java";
    static final String O = "polymon/src/main/java/io/ex/model/OrgId.java";
    static final String T = "polymon/src/test/java/io/ex/service/ExperimentServiceTest.java";
    static final String SQL = "polymon/src/main/resources/db/migrations/V42__experiment_org.sql";
    static final String TS = "firewatch/src/experiments/save.ts";
    static final String YML = "polymon/src/main/resources/application.yml";
    static final String MD = "docs/experiments.md";

    static final String ENV = "graphql.schema.DataFetchingEnvironment";
    static final String FS = "io.ex.handlers.graphql.ExperimentFetcher#save(" + ENV + ")";
    static final String FO = "io.ex.handlers.graphql.ExperimentFetcher#orgOf(" + ENV + ")";
    static final String FA = "io.ex.handlers.graphql.ExperimentFetcher#archive(" + ENV + ")";
    static final String CS = "io.ex.handlers.graphql.CommonFetchers#sync(io.ex.Fetcher)";
    static final String CL = "io.ex.handlers.graphql.CommonFetchers#logFailure(java.lang.Throwable)";
    static final String SS_BASE = "io.ex.service.ExperimentService#save(io.ex.model.Experiment)";
    static final String SS = "io.ex.service.ExperimentService#save(io.ex.model.Experiment,io.ex.model.OrgId)";
    static final String SR = "io.ex.service.ExperimentService#requireOrg(io.ex.model.Experiment,io.ex.model.OrgId)";
    static final String SA = "io.ex.service.ExperimentService#archiveAll(java.util.List)";
    static final String SL = "io.ex.service.ExperimentService#legacySave(io.ex.model.Experiment)";
    static final String DI = "io.ex.dao.ExperimentDao#insert(io.ex.model.Experiment)";
    static final String ME = "io.ex.model.Experiment#org";
    static final String OT = "io.ex.model.OrgId";
    static final String OV = "io.ex.model.OrgId#value";
    static final String OC = "io.ex.model.OrgId#<init>(java.lang.String)";
    static final String OM = "io.ex.model.OrgId#value()";
    static final String TC = "io.ex.service.ExperimentServiceTest";
    static final String TT = "io.ex.service.ExperimentServiceTest#savesWithOrg()";

    static final String IMPORT = "io.ex.handlers.rest.ImportController#importAll()";
    static final String RUN = "io.ex.jobs.ImportJob#run()";
    static final String BATCH = "io.ex.jobs.ImportJob#batch(java.util.List)";
    static final String FLUSH = "io.ex.jobs.ImportJob#flush()";
    static final String STORE = "io.ex.dao.Store#insert(io.ex.model.Experiment)";
    static final String JOB = "polymon/src/main/java/io/ex/jobs/ImportJob.java";

    static final EntryPointFact EP_SAVE = new EntryPointFact(
            SymbolId.of(FS),
            EntryPointKind.GRAPHQL_MUTATION,
            "GraphQL mutation saveExperiment",
            false,
            Map.of("type", "Mutation", "field", "saveExperiment", "wrapper", CS));
    static final EntryPointFact EP_ARCHIVE =
            entry(FA, EntryPointKind.GRAPHQL_MUTATION, "GraphQL mutation archiveExperiments");
    static final EntryPointFact EP_IMPORT = entry(IMPORT, EntryPointKind.REST, "POST /api/experiments/import");
    static final EntryPointFact EP_TEST = entry(TT, EntryPointKind.TEST, "Test ExperimentServiceTest#savesWithOrg");
    static final CrossCutting SYNC = new CrossCutting(
            SymbolId.of(CS),
            CrossCutting.Kind.GRAPHQL_WRAPPER,
            571,
            Set.of(EntryPointKind.GRAPHQL_QUERY, EntryPointKind.GRAPHQL_MUTATION, EntryPointKind.GRAPHQL_FIELD),
            List.of(EP_SAVE, EP_ARCHIVE),
            "wraps 571 GraphQL fetchers");

    static final Map<String, String> BASE = Map.of(
            F,
            src(
                    "package io.ex.handlers.graphql;",
                    "",
                    "public class ExperimentFetcher {",
                    "    public Object save(DataFetchingEnvironment env) {",
                    "        service.legacySave(env.getArgument(\"experiment\"));",
                    "        return null;",
                    "    }",
                    "",
                    "    public Object archive(DataFetchingEnvironment env) {",
                    "        service.archiveAll(env.getArgument(\"ids\"));",
                    "        return null;",
                    "    }",
                    "}"),
            C,
            src(
                    "package io.ex.handlers.graphql;",
                    "",
                    "public class CommonFetchers {",
                    "    public Object sync(Fetcher fetcher) {",
                    "        try {",
                    "            return fetcher.get();",
                    "        } catch (RuntimeException e) {",
                    "            logFailure(e);",
                    "            throw e;",
                    "        }",
                    "    }",
                    "",
                    "    private void logFailure(Throwable e) {",
                    "        log.warn(\"fetch failed\", e);",
                    "    }",
                    "}"),
            S,
            src(
                    "package io.ex.service;",
                    "",
                    "public class ExperimentService {",
                    "    public void save(Experiment e) {",
                    "        store.insert(e);",
                    "    }",
                    "",
                    "    public void archiveAll(List<Experiment> all) {",
                    "        all.forEach(e -> save(e));",
                    "    }",
                    "",
                    "    public void legacySave(Experiment e) {",
                    "        store.insert(e);",
                    "    }",
                    "}"),
            D,
            src(
                    "package io.ex.dao;",
                    "",
                    "public class ExperimentDao implements Store {",
                    "    public void insert(Experiment e) {",
                    "        jdbi.useHandle(h -> h.execute(\"insert into experiment values (?)\", e.id()));",
                    "    }",
                    "}"),
            M,
            src("package io.ex.model;", "", "public class Experiment {", "    private String id;", "}"),
            TS,
            src("export const save = (e) => api.save(e);"),
            YML,
            src("experiments:", "  enabled: true"),
            MD,
            src("# Experiments"));

    static final Map<String, String> HEAD = head();

    private static Map<String, String> head() {
        Map<String, String> head = new LinkedHashMap<>();
        head.put(
                F,
                src(
                        "package io.ex.handlers.graphql;",
                        "",
                        "public class ExperimentFetcher {",
                        "    public Object save(DataFetchingEnvironment env) {",
                        "        service.save(env.getArgument(\"experiment\"), orgOf(env));",
                        "        return null;",
                        "    }",
                        "",
                        "    private OrgId orgOf(DataFetchingEnvironment env) {",
                        "        return new OrgId(env.getContext().org());",
                        "    }",
                        "",
                        "    public Object archive(DataFetchingEnvironment env) {",
                        "        service.archiveAll(env.getArgument(\"ids\"));",
                        "        return null;",
                        "    }",
                        "}"));
        head.put(
                C,
                src(
                        "package io.ex.handlers.graphql;",
                        "",
                        "public class CommonFetchers {",
                        "    public Object sync(Fetcher fetcher) {",
                        "        try {",
                        "            return fetcher.get();",
                        "        } catch (Exception e) {",
                        "            logFailure(e);",
                        "            throw new RuntimeException(e);",
                        "        }",
                        "    }",
                        "",
                        "    private void logFailure(Throwable e) {",
                        "        log.warn(\"fetch failed for org {}\", Org.current(), e);",
                        "    }",
                        "}"));
        head.put(
                S,
                src(
                        "package io.ex.service;",
                        "",
                        "public class ExperimentService {",
                        "    public void save(Experiment e, OrgId org) {",
                        "        requireOrg(e, org);",
                        "        store.insert(e);",
                        "    }",
                        "",
                        "    private void requireOrg(Experiment e, OrgId org) {",
                        "        if (!org.equals(e.org())) {",
                        "            throw new IllegalArgumentException(\"wrong org\");",
                        "        }",
                        "    }",
                        "",
                        "    public void archiveAll(List<Experiment> all) {",
                        "        all.forEach(e -> save(e, e.org()));",
                        "    }",
                        "}"));
        head.put(
                D,
                src(
                        "package io.ex.dao;",
                        "",
                        "public class ExperimentDao implements Store {",
                        "    public void insert(Experiment e) {",
                        "        jdbi.useHandle(h -> h.execute(\"insert into experiment values (?, ?)\", e.id(), e.org()));",
                        "    }",
                        "}"));
        head.put(
                M,
                src(
                        "package io.ex.model;",
                        "",
                        "public class Experiment {",
                        "    private String id;",
                        "    private OrgId org;",
                        "}"));
        head.put(
                O,
                src(
                        "package io.ex.model;",
                        "",
                        "public final class OrgId {",
                        "    private final String value;",
                        "",
                        "    public OrgId(String value) {",
                        "        this.value = value;",
                        "    }",
                        "",
                        "    public String value() {",
                        "        return value;",
                        "    }",
                        "}"));
        head.put(
                T,
                src(
                        "package io.ex.service;",
                        "",
                        "class ExperimentServiceTest {",
                        "    @Test",
                        "    void savesWithOrg() {",
                        "        service.save(experiment, org);",
                        "    }",
                        "}"));
        head.put(SQL, src("alter table experiment add column org text;"));
        head.put(TS, src("export const save = (e, org) => api.save(e, org);"));
        head.put(YML, src("experiments:", "  enabled: true", "  orgScoped: true"));
        head.put(MD, src("# Experiments", "", "Experiments belong to an org."));
        return head;
    }

    private SavePerOrgPr() {}

    /** The PR with its changed symbols and the index's canned answers. */
    static PrFixture pr() {
        PrFixture pr = new PrFixture(BASE, HEAD)
                .ready()
                .modified(SymbolKind.METHOD, FS, F, "Object save(", ChangeKind.BODY)
                .added(SymbolKind.METHOD, FO, F, "OrgId orgOf(")
                .modified(SymbolKind.METHOD, CS, C, "Object sync(", ChangeKind.BODY)
                .modified(SymbolKind.METHOD, CL, C, "void logFailure(", ChangeKind.BODY)
                .modified(
                        SymbolKind.METHOD,
                        SS_BASE,
                        SS,
                        S,
                        "void save(Experiment e)",
                        "void save(Experiment e, OrgId org)",
                        ChangeKind.SIGNATURE,
                        ChangeKind.BODY)
                .added(SymbolKind.METHOD, SR, S, "void requireOrg(")
                .modified(SymbolKind.METHOD, SA, S, "void archiveAll(", ChangeKind.BODY)
                .removed(SymbolKind.METHOD, SL, S, "void legacySave(")
                .modified(SymbolKind.METHOD, DI, D, "void insert(", ChangeKind.BODY)
                .added(SymbolKind.FIELD, ME, M, "OrgId org;")
                .added(SymbolKind.CLASS, OT, O, "final class OrgId")
                .added(SymbolKind.FIELD, OV, O, "String value;")
                .added(SymbolKind.CONSTRUCTOR, OC, O, "public OrgId(")
                .added(SymbolKind.METHOD, OM, O, "String value()")
                .added(SymbolKind.CLASS, TC, T, "class ExperimentServiceTest")
                .added(SymbolKind.METHOD, TT, T, "void savesWithOrg()");
        answers(pr);
        return pr;
    }

    private static CallSite call(String caller, String callee, String path, int line, int depth) {
        return PrFixture.site(caller, callee, path, line, depth);
    }

    private static CallSite byName(String caller, String callee, String path, int line, int depth) {
        return PrFixture.site(caller, callee, path, line, depth, Confidence.NAME, Optional.empty());
    }

    private static CallSite dispatch(String caller, String callee, String path, int line, int depth) {
        return PrFixture.site(caller, callee, path, line, depth, Confidence.DISPATCH, Optional.of(STORE));
    }

    private static CallSite steps(String caller, String callee, String path, int line) {
        return call(caller, callee, path, line, 1);
    }

    private static void answers(PrFixture pr) {
        var intel = pr.intel;
        intel.callers(SymbolId.of(FO), List.of(call(FS, FO, F, 5, 1)));
        intel.callers(
                SymbolId.of(SS),
                List.of(
                        call(FS, SS, F, 5, 1),
                        call(SA, SS, S, 16, 1),
                        call(TT, SS, T, 6, 1),
                        byName(FA, SA, F, 14, 2)));
        intel.callers(
                SymbolId.of(SR),
                List.of(call(SS, SR, S, 5, 1), call(FS, SS, F, 5, 2), call(SA, SS, S, 16, 2), call(TT, SS, T, 6, 2)));
        intel.callers(SymbolId.of(SA), List.of(byName(FA, SA, F, 14, 1)));
        intel.callers(
                SymbolId.of(DI),
                List.of(
                        dispatch(SS, DI, S, 6, 1),
                        call(FLUSH, DI, JOB, 30, 1),
                        call(FS, SS, F, 5, 2),
                        call(SA, SS, S, 16, 2),
                        call(TT, SS, T, 6, 2),
                        call(BATCH, FLUSH, JOB, 20, 2)));
        intel.callers(
                SymbolId.of(CS),
                List.of(
                        call("io.ex.handlers.graphql.Wiring#register()", CS, C, 40, 1),
                        call("io.ex.handlers.graphql.AdminWiring#register()", CS, C, 41, 1)));
        intel.callers(SymbolId.of(CL), List.of(call(CS, CL, C, 8, 1)));
        intel.callers(SymbolId.of(OC), List.of(call(FO, OC, F, 10, 1)));
        intel.callers(SymbolId.of(SL), List.of(call(FS, SL, F, 5, 1)));

        intel.callees(SymbolId.of(FS), List.of(steps(FS, SS, F, 5), steps(FS, FO, F, 5)));
        intel.callees(SymbolId.of(SS), List.of(steps(SS, SR, S, 5), steps(SS, STORE, S, 6)));
        intel.callees(
                SymbolId.of(SA),
                List.of(steps(SA, SS, S, 16), steps(SA, "java.util.List#forEach(java.util.function.Consumer)", S, 16)));
        intel.callees(SymbolId.of(CS), List.of(steps(CS, "io.ex.Fetcher#get()", C, 6), steps(CS, CL, C, 8)));
        intel.callees(
                SymbolId.of(FO),
                List.of(new CallSite(
                        SymbolId.of(FO),
                        SymbolId.of(OC),
                        RepoPath.of(F),
                        10,
                        ReferenceKind.CONSTRUCTOR_CALL,
                        Confidence.RESOLVED,
                        Optional.empty(),
                        1)));
        intel.callees(SymbolId.of(TT), List.of(steps(TT, SS, T, 6)));

        intel.paths(SymbolId.of(FS), List.of(new EntryPath(EP_SAVE, List.of())));
        intel.paths(SymbolId.of(FO), List.of(new EntryPath(EP_SAVE, List.of(call(FS, FO, F, 5, 1)))));
        intel.paths(
                SymbolId.of(SS),
                List.of(
                        new EntryPath(EP_SAVE, List.of(call(FS, SS, F, 5, 1))),
                        new EntryPath(EP_ARCHIVE, List.of(byName(FA, SA, F, 14, 2), call(SA, SS, S, 16, 1))),
                        new EntryPath(EP_TEST, List.of(call(TT, SS, T, 6, 1)))));
        intel.paths(
                SymbolId.of(SR),
                List.of(
                        new EntryPath(EP_SAVE, List.of(call(FS, SS, F, 5, 2), call(SS, SR, S, 5, 1))),
                        new EntryPath(
                                EP_ARCHIVE,
                                List.of(byName(FA, SA, F, 14, 3), call(SA, SS, S, 16, 2), call(SS, SR, S, 5, 1))),
                        new EntryPath(EP_TEST, List.of(call(TT, SS, T, 6, 2), call(SS, SR, S, 5, 1)))));
        intel.paths(SymbolId.of(SA), List.of(new EntryPath(EP_ARCHIVE, List.of(byName(FA, SA, F, 14, 1)))));
        intel.paths(
                SymbolId.of(DI),
                List.of(
                        new EntryPath(EP_SAVE, List.of(call(FS, SS, F, 5, 2), dispatch(SS, DI, S, 6, 1))),
                        new EntryPath(
                                EP_ARCHIVE,
                                List.of(byName(FA, SA, F, 14, 3), call(SA, SS, S, 16, 2), dispatch(SS, DI, S, 6, 1))),
                        new EntryPath(
                                EP_IMPORT,
                                List.of(
                                        call(
                                                IMPORT,
                                                RUN,
                                                "polymon/src/main/java/io/ex/handlers/rest/Import.java",
                                                9,
                                                4),
                                        call(RUN, BATCH, JOB, 10, 3),
                                        call(BATCH, FLUSH, JOB, 20, 2),
                                        call(FLUSH, DI, JOB, 30, 1))),
                        new EntryPath(EP_TEST, List.of(call(TT, SS, T, 6, 2), dispatch(SS, DI, S, 6, 1)))));
        intel.crossCutting(SymbolId.of(CS), SYNC);
        intel.paths(
                SymbolId.of(CL),
                new PathResult(List.of(), false, Set.of(EntryPointKind.values()), false, Optional.of(SYNC)));
        intel.callers(SymbolId.of(CL), new CallerResult(List.of(call(CS, CL, C, 8, 1)), false));
        intel.paths(
                SymbolId.of(OC),
                List.of(new EntryPath(EP_SAVE, List.of(call(FS, FO, F, 5, 2), call(FO, OC, F, 10, 1)))));
        intel.paths(SymbolId.of(TT), List.of(new EntryPath(EP_TEST, List.of())));
        intel.paths(SymbolId.of(SL), List.of(new EntryPath(EP_SAVE, List.of(call(FS, SL, F, 5, 1)))));

        intel.graphDiff(new GraphDiff(
                Set.of(
                        edge(FS, SS, ReferenceKind.CALL),
                        edge(FS, FO, ReferenceKind.CALL),
                        edge(FO, OC, ReferenceKind.CONSTRUCTOR_CALL),
                        edge(SS, SR, ReferenceKind.CALL),
                        edge(SA, SS, ReferenceKind.CALL),
                        edge(TT, SS, ReferenceKind.CALL)),
                Set.of(edge(FS, SL, ReferenceKind.CALL), edge(SA, SS_BASE, ReferenceKind.CALL))));
    }

    private static Edge edge(String from, String to, ReferenceKind kind) {
        return new Edge(SymbolId.of(from), SymbolId.of(to), kind);
    }

    static OverlayQuery overlay(PrFixture pr) {
        return new InMemoryOverlay(Optional.of(pr.base))
                .module("polymon", "polymon/")
                .note(new OverlayNote(
                        "polymon",
                        "contract",
                        Optional.of(SymbolId.of(SS)),
                        Optional.of(RepoPath.of(S)),
                        "save checks that the experiment belongs to the caller's org",
                        false))
                .note(new OverlayNote(
                        "polymon",
                        "logic",
                        Optional.of(SymbolId.of(DI)),
                        Optional.of(RepoPath.of(D)),
                        "insert writes one row per experiment",
                        true));
    }

    static ImpactReport impact(PrFixture pr) {
        return new ImpactAnalyser().analyse(pr.changes(), pr.facts, pr.intel, Optional.of(overlay(pr)));
    }

    /** The signals ANA-3 would give, by hand. */
    static SignalReport signals() {
        SignalWeights w = SignalWeights.defaults();
        List<Signal> signals = new ArrayList<>();
        signals.add(signal(
                w, "untested-change", Optional.of(FS), Optional.of(F), OptionalInt.of(4), "no test reaches save"));
        signals.add(signal(
                w,
                "untested-change",
                Optional.of(SA),
                Optional.of(S),
                OptionalInt.of(15),
                "no test reaches archiveAll"));
        signals.add(signal(
                w, "query-in-loop", Optional.empty(), Optional.of(S), OptionalInt.of(16), "a DAO call inside a loop"));
        signals.add(signal(
                w, "broad-catch", Optional.empty(), Optional.of(C), OptionalInt.of(7), "catch (Exception) added"));
        signals.add(signal(
                w, "new-config-key", Optional.empty(), Optional.of(YML), OptionalInt.of(3), "new key orgScoped"));
        signals.add(signal(
                w,
                "new-dependency",
                Optional.empty(),
                Optional.of("maven_install.json"),
                OptionalInt.empty(),
                "new artefact"));
        return new SignalReport(signals, List.of());
    }

    private static Signal signal(
            SignalWeights w,
            String kind,
            Optional<String> symbol,
            Optional<String> path,
            OptionalInt line,
            String message) {
        return new Signal(kind, symbol.map(SymbolId::of), path.map(RepoPath::of), line, message, w.weight(kind));
    }

    /** One open finding the user has not decided. */
    static FindingQuery findings() {
        FindingView open = new FindingView(
                new FindingKey("01JDZQ0000000000000000000F"),
                new PrNumber(7),
                Optional.of(new FindingFileId(new PrNumber(7), Severity.WARNING, 1)),
                Severity.WARNING,
                "Archive skips the org check",
                Introduced.INTRODUCED,
                FindingOrigin.FILE,
                FindingStatus.OPEN,
                List.of(),
                List.of());
        return new StubFindings(Map.of(open.fileId().orElseThrow(), open));
    }

    /** The plan input. */
    static PlanInput input(PrFixture pr) {
        return new PlanInput(pr.scope(), pr.diff(), pr.changes(), impact(pr), signals(), pr.git, findings());
    }

    static PlanReport plan() {
        PrFixture pr = pr();
        return new PlanBuilder().build(input(pr));
    }

    /** Findings answered from a map. */
    record StubFindings(Map<FindingFileId, FindingView> pending) implements FindingQuery {
        @Override
        public List<FindingView> findings(PrNumber pr) {
            return List.copyOf(pending.values());
        }

        @Override
        public Optional<FindingView> finding(FindingKey key) {
            return pending.values().stream().filter(f -> f.key().equals(key)).findFirst();
        }

        @Override
        public List<FindingSubmission> submissions(JobId job) {
            return List.of();
        }

        @Override
        public Map<FindingFileId, FindingView> pendingDecisions(PrNumber pr) {
            return pending;
        }

        @Override
        public Map<FindingFileId, Disposition> latestDispositions(PrNumber pr) {
            return Map.of();
        }
    }
}
