package dev.joao.skeptic.index;

import dev.joao.skeptic.core.code.IndexStatus;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.process.ProcessRunner;
import dev.joao.skeptic.index.internal.HeapPeak;
import dev.joao.skeptic.index.internal.bind.JdtBatch;
import dev.joao.skeptic.index.internal.classpath.Classpath;
import dev.joao.skeptic.index.internal.classpath.ClasspathBuilder;
import dev.joao.skeptic.index.internal.db.IndexWriter;
import dev.joao.skeptic.index.internal.entry.EntryNotes;
import dev.joao.skeptic.index.internal.entry.EntryPointTap;
import dev.joao.skeptic.index.internal.entry.SchemaCheck;
import dev.joao.skeptic.index.internal.extract.FactExtractor;
import dev.joao.skeptic.index.internal.extract.ResolutionStats;
import dev.joao.skeptic.index.internal.extract.UnitVisitor;
import dev.joao.skeptic.index.internal.extract.UnitVisitors;
import dev.joao.skeptic.index.internal.generate.ImmutablesGenerator;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Stream;
import javax.sql.DataSource;
import org.jspecify.annotations.Nullable;

/**
 * Indexes one commit's Java sources into {@code index.db} (DESIGN §9.2, S1):
 *
 * <ol>
 *   <li>the classpath from {@code maven_install.json} and the Bazel repository cache, reporting missing artefacts
 *   <li>Immutables sources generated with {@code javac -proc:only}
 *   <li>one JDT batch bind of every {@code .java} file plus the generated ones, extracting each unit as it is bound
 *   <li>the commit marked {@code READY}, or {@code FAILED} with the reason
 * </ol>
 *
 * <p>The caller provides a checkout of the commit (a temporary export, never the main clone) and deletes it after.
 * Generated sources are bound so that references to them resolve, but their own declarations are not stored, since
 * they are not files of the commit. Symbolic links in the tree are skipped, so a commit can't make the indexer read
 * outside it. Running {@link #index} for a commit that is already indexed replaces its facts once the new run is
 * {@code READY}. Until then, and if the new run fails, readers keep the earlier facts.
 */
public final class JavaIndexer {

    private static final String MAVEN_INSTALL = "maven_install.json";

    /** The bind thread's stack. Reserved address space, committed only as deep recursion uses it. */
    static final long BIND_STACK_BYTES = 512L * 1024 * 1024;

    private final IndexStore store;
    private final DataSource dataSource;
    private final ProcessRunner processes;
    private final Clock clock;
    private final IndexerConfig config;
    private final List<UnitVisitor> visitors;

    public JavaIndexer(DataSource dataSource, ProcessRunner processes, Clock clock, IndexerConfig config) {
        this(dataSource, processes, clock, config, UnitVisitors.defaults());
    }

    JavaIndexer(
            DataSource dataSource,
            ProcessRunner processes,
            Clock clock,
            IndexerConfig config,
            List<UnitVisitor> visitors) {
        this.store = new IndexStore(dataSource);
        this.dataSource = dataSource;
        this.processes = processes;
        this.clock = clock;
        this.config = config;
        this.visitors = List.copyOf(visitors);
    }

    /** Indexes the checkout at {@code sourceRoot} as {@code commit}. Never throws for a bad tree: see the report. */
    public IndexReport index(CommitSha commit, Path sourceRoot) {
        Instant startedAt = clock.instant();
        long id = store.begin(commit, startedAt);
        boolean recorded = false;
        Path workDir = null;
        try {
            workDir =
                    Files.createTempDirectory(Files.createDirectories(config.workRoot()), "index-" + commit.shortHex());
            run(id, sourceRoot.toAbsolutePath().normalize(), workDir);
            recorded = true;
        } catch (IOException | RuntimeException e) {
            store.failed(id, failure(e), clock.instant());
            recorded = true;
        } finally {
            if (!recorded) {
                store.failed(id, "aborted", clock.instant());
            }
            if (workDir != null) {
                deleteTree(workDir);
            }
        }
        // The run's own row: a failed re-index reports its failure while the commit keeps its earlier facts
        return store.run(id).orElseGet(() -> deleted(commit, startedAt));
    }

    /** What a run reports when its row was deleted under it, which the store's lifecycle doesn't do itself. */
    private IndexReport deleted(CommitSha commit, Instant startedAt) {
        return new IndexReport(
                commit,
                IndexStatus.State.FAILED,
                0,
                0,
                0,
                0,
                Map.of(),
                List.of(),
                0,
                Optional.of("The run's record was deleted while it was indexing."),
                startedAt,
                Optional.empty(),
                Optional.empty(),
                OptionalLong.empty());
    }

    private void run(long id, Path root, Path workDir) throws IOException {
        Map<String, RepoPath> sources = javaFiles(root);
        if (sources.isEmpty()) {
            // A READY index of nothing would answer "no callers" for everything (I-7)
            throw new IllegalStateException("No .java files in the tree: nothing to index.");
        }
        List<String> notes = new ArrayList<>();

        Classpath classpath = classpath(root, workDir, notes);
        if (classpath.overLimit() > 0) {
            notes.add(classpath.overLimit() + " jars over the classpath limit of " + ClasspathBuilder.MAX_JARS
                    + " left out.");
        }
        Optional<Path> generated = generate(sources, classpath, workDir, notes);
        List<Path> files = new ArrayList<>();
        sources.keySet().forEach(p -> files.add(Path.of(p)));
        List<Path> generatedFiles = generated.map(JavaIndexer::javaFilesIn).orElse(List.of());
        files.addAll(generatedFiles);

        ResolutionStats stats = new ResolutionStats();
        FactExtractor extractor = new FactExtractor(stats, visitors);
        List<EntryNotes> entryNotes = entryNotes();
        entryNotes.forEach(EntryNotes::drain);
        long heapPeak;
        int compileErrors;
        List<SchemaCheck.Registration> registrations;
        try (IndexWriter writer = new IndexWriter(dataSource, id);
                HeapPeak heap = HeapPeak.start()) {
            sources.values().forEach(writer::registerFile);
            EntryPointTap tap = new EntryPointTap(writer);
            onBindThread(() -> JdtBatch.bind(files, classpath.jars(), config.javaRelease(), (file, unit) -> {
                RepoPath path = sources.get(file);
                if (path != null) {
                    extractor.extract(unit, path, read(Path.of(file)), tap);
                }
            }));
            heapPeak = heap.peakBytes();
            writer.flush();
            compileErrors = writer.compileErrors();
            registrations = tap.registrations();
        }
        notes.addAll(extractor.notes());
        entryNotes.forEach(n -> notes.addAll(n.drain()));
        SchemaCheck.Outcome schema = SchemaCheck.check(root, registrations);
        notes.addAll(schema.notes());

        store.ready(
                id,
                new IndexStore.Completion(
                        sources.size(),
                        generatedFiles.size(),
                        stats.strictRate(),
                        stats.callSites(),
                        stats.unresolvedByPackage(),
                        classpath.missing(),
                        compileErrors,
                        notes.isEmpty() ? Optional.empty() : Optional.of(String.join(" ", notes)),
                        heapPeak > 0 ? OptionalLong.of(heapPeak) : OptionalLong.empty(),
                        extractor.skippedUnits(),
                        schema.check()),
                clock.instant());
    }

    /** The notes of the entry point visitors, each once however many visitors share it. */
    private List<EntryNotes> entryNotes() {
        Set<EntryNotes> all = Collections.newSetFromMap(new IdentityHashMap<>());
        for (UnitVisitor visitor : visitors) {
            if (visitor instanceof EntryNotes.Noting noting) {
                all.add(noting.notes());
            }
        }
        return List.copyOf(all);
    }

    /**
     * Runs the bind on its own thread with a {@value #BIND_STACK_BYTES}-byte stack, since JDT and the extraction
     * recurse once per nested expression. A {@code StackOverflowError} even so (I-2) fails the run with its reason
     * instead of reaching the caller.
     */
    static void onBindThread(Runnable bind) {
        AtomicReference<@Nullable Throwable> failure = new AtomicReference<>();
        Thread thread = new Thread(
                null,
                () -> {
                    try {
                        bind.run();
                    } catch (RuntimeException | Error e) {
                        failure.set(e);
                    }
                },
                "index-bind",
                BIND_STACK_BYTES);
        thread.start();
        try {
            thread.join();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted while binding", e);
        }
        Throwable thrown = failure.get();
        switch (thrown) {
            case null -> {}
            case RuntimeException e -> throw e;
            case StackOverflowError e ->
                throw new IllegalStateException(
                        "StackOverflowError in the JDT bind: an expression nests too deeply", e);
            case Error e -> throw e;
            default -> throw new IllegalStateException(thrown);
        }
    }

    private Classpath classpath(Path root, Path workDir, List<String> notes) {
        Path mavenInstall = root.resolve(MAVEN_INSTALL);
        if (config.bazelCache().isEmpty()) {
            notes.add("No Bazel cache configured: bound against the JDK only.");
            return ClasspathBuilder.empty();
        }
        if (!Files.isRegularFile(mavenInstall, LinkOption.NOFOLLOW_LINKS)) {
            notes.add("No " + MAVEN_INSTALL + ": bound against the JDK only.");
            return ClasspathBuilder.empty();
        }
        return new ClasspathBuilder().build(mavenInstall, config.bazelCache().get(), workDir.resolve("classpath"));
    }

    private Optional<Path> generate(
            Map<String, RepoPath> sources, Classpath classpath, Path workDir, List<String> notes) throws IOException {
        if (config.immutables().isEmpty() || config.bazelCache().isEmpty()) {
            return Optional.empty();
        }
        ImmutablesProcessor processor = config.immutables().get();
        Optional<Path> cached = ClasspathBuilder.cached(config.bazelCache().get(), processor.sha256());
        if (cached.isEmpty() || !processor.sha256().equals(sha256(cached.get()))) {
            notes.add("Immutables processor " + processor.coordinate() + ":" + processor.version()
                    + " not in the Bazel cache: no sources generated.");
            return Optional.empty();
        }
        Path processorDir = Files.createDirectories(workDir.resolve("processor"));
        Path jar = ClasspathBuilder.link(cached.get(), processorDir.resolve(processor.jarName()));
        Path generation = Files.createDirectories(workDir.resolve("generation"));
        ImmutablesGenerator.Result result = new ImmutablesGenerator(processes)
                .generate(new ImmutablesGenerator.Request(
                        sources.keySet().stream().map(Path::of).toList(),
                        classpath.jars(),
                        jar,
                        generation,
                        config.javac(),
                        config.javaRelease(),
                        config.generationTimeout()));
        if (result.sourceDir().isEmpty() && result.inputs() > 0) {
            notes.add("Immutables generation produced nothing from " + result.inputs() + " inputs: "
                    + firstLine(result.detail()));
        }
        return result.sourceDir();
    }

    /** Every regular {@code .java} file under {@code root}, absolute path to repository path, sorted. */
    private static Map<String, RepoPath> javaFiles(Path root) throws IOException {
        Map<String, RepoPath> files = new LinkedHashMap<>();
        try (Stream<Path> walk = Files.walk(root)) {
            walk.filter(p -> p.getFileName().toString().endsWith(".java"))
                    .filter(p -> Files.isRegularFile(p, LinkOption.NOFOLLOW_LINKS))
                    .sorted()
                    .forEach(p -> files.put(
                            p.toString(),
                            RepoPath.of(root.relativize(p).toString().replace('\\', '/'))));
        }
        return files;
    }

    private static List<Path> javaFilesIn(Path dir) {
        try (Stream<Path> walk = Files.walk(dir)) {
            return walk.filter(p -> p.toString().endsWith(".java")).sorted().toList();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static String read(Path file) {
        try {
            return new String(Files.readAllBytes(file), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    static String sha256(Path file) {
        try (InputStream in = new DigestInputStream(Files.newInputStream(file), MessageDigest.getInstance("SHA-256"))) {
            in.transferTo(java.io.OutputStream.nullOutputStream());
            return HexFormat.of()
                    .formatHex(((DigestInputStream) in).getMessageDigest().digest());
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String firstLine(String text) {
        String trimmed = text.strip();
        int newline = trimmed.indexOf('\n');
        return newline < 0 ? trimmed : trimmed.substring(0, newline);
    }

    /**
     * What a failed run stores: {@link IndexStore#BUSY} when {@code index.db} was busy anywhere in the cause chain
     * (SQLite's BUSY or LOCKED, as a code or in a message), so a scheduler indexes the commit again, else the
     * exception's own description.
     */
    static String failure(Exception e) {
        for (Throwable t = e; t != null; t = t.getCause() == t ? null : t.getCause()) {
            if (t instanceof java.sql.SQLException sql && (sql.getErrorCode() == 5 || sql.getErrorCode() == 6)) {
                return IndexStore.BUSY;
            }
            String message = String.valueOf(t.getMessage());
            if (message.contains("SQLITE_BUSY")
                    || message.contains("SQLITE_LOCKED")
                    || message.contains("database is locked")) {
                return IndexStore.BUSY;
            }
        }
        return describe(e);
    }

    private static String describe(Exception e) {
        String message = e.getMessage();
        return e.getClass().getSimpleName() + (message == null ? "" : ": " + message);
    }

    private static void deleteTree(Path dir) {
        try (Stream<Path> walk = Files.walk(dir)) {
            walk.sorted(Comparator.reverseOrder()).forEach(p -> {
                try {
                    Files.deleteIfExists(p);
                } catch (IOException e) {
                    // Best effort: the work root is temporary
                }
            });
        } catch (IOException e) {
            // Best effort
        }
    }
}
