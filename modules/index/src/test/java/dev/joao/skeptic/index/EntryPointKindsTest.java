package dev.joao.skeptic.index;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

import dev.joao.skeptic.core.code.EntryPointFact;
import dev.joao.skeptic.core.code.EntryPointKind;
import dev.joao.skeptic.core.code.IndexStatus;
import dev.joao.skeptic.core.code.SymbolKind;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.index.entry.EntryDetail;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The entry point kinds other than GraphQL (DESIGN §9.5), each with what must count and what must not: REST mapping
 * forms, filters by the servlet {@code Filter} binding, advice handlers, migrations, executors and threads, lifecycle
 * callbacks and tests.
 */
class EntryPointKindsTest {

    private static final CommitSha COMMIT = IndexFixture.sha('f');

    private static final Map<String, String> STUBS = Map.ofEntries(
            Map.entry("web/RestController.java", "package web; public @interface RestController {}"),
            Map.entry("web/RequestMethod.java", "package web; public enum RequestMethod { GET, POST, PUT, DELETE }"),
            Map.entry(
                    "web/RequestMapping.java",
                    "package web; public @interface RequestMapping {"
                            + " String[] value() default {}; String[] path() default {};"
                            + " RequestMethod[] method() default {}; }"),
            Map.entry(
                    "web/GetMapping.java",
                    "package web; public @interface GetMapping { String[] value() default {}; }"),
            Map.entry(
                    "web/PatchMapping.java",
                    "package web; public @interface PatchMapping { String[] value() default {}; }"),
            Map.entry("web/ControllerAdvice.java", "package web; public @interface ControllerAdvice {}"),
            Map.entry(
                    "web/ExceptionHandler.java",
                    "package web; public @interface ExceptionHandler { Class<?>[] value() default {}; }"),
            Map.entry(
                    "jakarta/servlet/Filter.java",
                    "package jakarta.servlet; public interface Filter { void doFilter(Object a, Object b, Object c); }"),
            Map.entry(
                    "query/Filter.java",
                    "package query; public interface Filter { void doFilter(Object a, Object b, Object c); }"),
            Map.entry(
                    "flyway/JavaMigration.java",
                    "package flyway; public interface JavaMigration { void migrate(Object context); }"),
            Map.entry("spring/PostConstruct.java", "package spring; public @interface PostConstruct {}"),
            Map.entry(
                    "spring/DisposableBean.java",
                    "package spring; public interface DisposableBean { void destroy(); }"),
            Map.entry(
                    "spring/SmartLifecycle.java",
                    "package spring; public interface SmartLifecycle { void start(); void stop(); }"),
            Map.entry(
                    "spring/TaskScheduler.java",
                    "package spring; public interface TaskScheduler { void schedule(Runnable task, long at); }"),
            Map.entry("junit/ParameterizedTest.java", "package junit; public @interface ParameterizedTest {}"));

    @TempDir
    Path temp;

    private IndexFixture fixture;

    @BeforeEach
    void setUp() {
        fixture = new IndexFixture(temp);
    }

    @AfterEach
    void tearDown() {
        fixture.close();
    }

    private List<EntryPointFact> index(String path, String source) {
        Map<String, String> sources = new HashMap<>(STUBS);
        sources.put(path, source);
        IndexReport report = fixture.index(COMMIT, sources);
        assertThat(report.state()).as(report.error().orElse("")).isEqualTo(IndexStatus.State.READY);
        return fixture.facts().entryPoints(COMMIT);
    }

    @Test
    void restJoinsTheClassPrefixAndTakesVerbsFromEveryMappingForm() {
        List<EntryPointFact> found = index("app/C.java", """
                package app;
                import web.*;
                @RestController
                @RequestMapping("/api/c/")
                public class C {
                    static final String ITEMS = "items";
                    @GetMapping({"/", "/all"})
                    public void list() {}
                    @RequestMapping(path = "/" + ITEMS + "/{id}", method = {RequestMethod.PUT, RequestMethod.DELETE})
                    public void change(long id) {}
                    @RequestMapping("any")
                    public void any() {}
                    @PatchMapping
                    public void patch() {}
                    public void notMapped() {}
                }
                """);

        assertThat(found)
                .extracting(EntryPointFact::displayName, e -> e.symbol().value())
                .containsExactly(
                        tuple("GET /api/c", "app.C#list()"),
                        tuple("GET /api/c/all", "app.C#list()"),
                        tuple("PUT /api/c/items/{id}", "app.C#change(long)"),
                        tuple("DELETE /api/c/items/{id}", "app.C#change(long)"),
                        tuple("ANY /api/c/any", "app.C#any()"),
                        tuple("PATCH /api/c", "app.C#patch()"));
        assertThat(found.get(2).detail())
                .containsEntry(EntryDetail.VERB, "PUT")
                .containsEntry(EntryDetail.PATH, "/api/c/items/{id}")
                .containsEntry(EntryDetail.CLASS, "app.C")
                .containsEntry(EntryDetail.AT, "app/C.java:10");
    }

    @Test
    void mappingsOutsideARestControllerAreNotEndpoints() {
        assertThat(index("app/C.java", """
                        package app;
                        import web.*;
                        @RequestMapping("/api")
                        public class C {
                            @GetMapping("/x")
                            public void x() {}
                        }
                        """)).isEmpty();
    }

    @Test
    void filtersAreServletFilterSubtypesOnlyAndCrossCutting() {
        List<EntryPointFact> found = index("app/F.java", """
                package app;
                public class F {
                    public static class Servlet implements jakarta.servlet.Filter {
                        public void doFilter(Object a, Object b, Object c) {}
                    }
                    public static class Sub extends Servlet {}
                    public abstract static class Base implements jakarta.servlet.Filter {}
                    public static class Query implements query.Filter {
                        public void doFilter(Object a, Object b, Object c) {}
                    }
                }
                """);

        assertThat(found)
                .extracting(EntryPointFact::displayName, e -> e.symbol().value(), EntryPointFact::crossCutting)
                .containsExactly(
                        tuple(
                                "Filter Servlet (every matching request)",
                                "app.F$Servlet#doFilter(java.lang.Object,java.lang.Object,java.lang.Object)",
                                true),
                        tuple(
                                "Filter Sub (every matching request)",
                                "app.F$Servlet#doFilter(java.lang.Object,java.lang.Object,java.lang.Object)",
                                true));
        assertThat(found)
                .extracting(e -> e.detail().get(EntryDetail.CLASS))
                .containsExactly("app.F$Servlet", "app.F$Sub");
    }

    @Test
    void errorHandlersNeedTheAdviceAndNameTheirExceptions() {
        List<EntryPointFact> found = index("app/A.java", """
                package app;
                import web.*;
                @ControllerAdvice
                public class A {
                    @ExceptionHandler({IllegalStateException.class, IllegalArgumentException.class})
                    public void two(Exception e) {}
                    @ExceptionHandler
                    public void fromParameter(java.io.IOException e, String other) {}
                    public void notAHandler(Exception e) {}
                    static class NoAdvice {
                        @ExceptionHandler
                        public void ignored(Exception e) {}
                    }
                }
                """);

        assertThat(found)
                .extracting(
                        EntryPointFact::displayName,
                        e -> e.detail().get(EntryDetail.EXCEPTION),
                        EntryPointFact::crossCutting)
                .containsExactly(
                        tuple(
                                "Error handler A#two",
                                "java.lang.IllegalStateException,java.lang.IllegalArgumentException",
                                true),
                        tuple("Error handler A#fromParameter", "java.io.IOException", true));
        assertThat(found).allSatisfy(e -> assertThat(e.kind()).isEqualTo(EntryPointKind.ERROR_HANDLER));
    }

    @Test
    void migrationsImplementJavaMigrationAndRunMigrate() {
        List<EntryPointFact> found = index("db/V2__Add.java", """
                package db;
                public class V2__Add implements flyway.JavaMigration {
                    public void migrate(Object context) {}
                    abstract static class NotRun implements flyway.JavaMigration {}
                }
                """);

        assertThat(found)
                .extracting(
                        EntryPointFact::kind,
                        EntryPointFact::displayName,
                        e -> e.symbol().value())
                .containsExactly(
                        tuple(EntryPointKind.MIGRATION, "Migration V2__Add", "db.V2__Add#migrate(java.lang.Object)"));
    }

    @Test
    void backgroundTasksAreWhatExecutorsAndThreadsRunInAnyMember() {
        List<EntryPointFact> found = index("app/B.java", """
                package app;
                import java.util.concurrent.ExecutorService;
                import java.util.concurrent.Executors;
                public class B {
                    static final ExecutorService POOL = Executors.newCachedThreadPool();
                    private final Runnable field = () -> POOL.execute(() -> work());
                    static {
                        POOL.submit(() -> work());
                    }
                    void start(spring.TaskScheduler scheduler, Other other) {
                        scheduler.schedule(B::work, 5);
                        new Thread(new Runnable() {
                            public void run() {}
                        }).start();
                        new Thread() {
                            public void run() {}
                        }.start();
                        other.submit(() -> work());
                        Runnable task = B::work;
                        POOL.execute(task);
                    }
                    static void work() {}
                    interface Other {
                        void submit(Runnable r);
                    }
                }
                """);

        assertThat(found)
                .extracting(
                        e -> e.symbol().value(),
                        e -> e.detail().get(EntryDetail.SCHEDULER),
                        EntryPointFact::displayName)
                .containsExactlyInAnyOrder(
                        tuple("app.B#field$lambda2", "ExecutorService#execute", "Background task in B"),
                        tuple("app.B#<clinit>$lambda1", "ExecutorService#submit", "Background task in B"),
                        tuple("app.B#work()", "TaskScheduler#schedule", "Scheduled task in B#start"),
                        tuple("app.B$1#run()", "new Thread", "Thread in B#start"),
                        tuple("app.B$2#run()", "new Thread", "Thread in B#start"));
        // Each lambda symbol is one the core extraction declared
        assertThat(found)
                .filteredOn(e -> e.symbol().value().contains("$lambda"))
                .allSatisfy(e -> assertThat(fixture.facts().symbol(COMMIT, e.symbol()))
                        .hasValueSatisfying(s -> assertThat(s.kind()).isEqualTo(SymbolKind.LAMBDA)));
    }

    @Test
    void lifecycleCallbacksByAnnotationAndByInterface() {
        List<EntryPointFact> found = index("app/L.java", """
                package app;
                public class L implements spring.DisposableBean, spring.SmartLifecycle {
                    @spring.PostConstruct
                    void init() {}
                    public void destroy() {}
                    public void start() {}
                    public void stop() {}
                    static class NotLifecycle {
                        public void start() {}
                        public void destroy() {}
                    }
                }
                """);

        assertThat(found)
                .extracting(EntryPointFact::displayName, e -> e.detail().get(EntryDetail.PHASE))
                .containsExactly(
                        tuple("Startup L#init", "startup"),
                        tuple("Shutdown L#destroy", "shutdown"),
                        tuple("Startup L#start", "startup"),
                        tuple("Shutdown L#stop", "shutdown"));
    }

    @Test
    void testsAreTheMethodsTestAnnotationsCounts() {
        List<EntryPointFact> found = index("app/T.java", """
                package app;
                public class T {
                    @junit.ParameterizedTest
                    void cases() {}
                    void helper() {}
                }
                """);

        assertThat(found)
                .extracting(
                        EntryPointFact::kind,
                        EntryPointFact::displayName,
                        e -> e.symbol().value())
                .containsExactly(tuple(EntryPointKind.TEST, "Test T#cases", "app.T#cases()"));
    }
}
