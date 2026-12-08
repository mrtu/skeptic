package dev.joao.skeptic.index;

import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.process.ProcessRunner;
import dev.joao.skeptic.index.internal.HeapPeak;
import dev.joao.skeptic.index.internal.bind.JdtBatch;
import dev.joao.skeptic.index.internal.classpath.Classpath;
import dev.joao.skeptic.index.internal.classpath.ClasspathBuilder;
import dev.joao.skeptic.index.internal.db.IndexWriter;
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
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.stream.Stream;
import javax.sql.DataSource;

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
 * outside it. Running {@link #index} for a commit that is already indexed replaces its facts.
 */
public final class JavaIndexer {

    private static final String MAVEN_INSTALL = "maven_install.json";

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
        long id = store.begin(commit, clock.instant());
        boolean recorded = false;
        Path workDir = null;
        try {
            workDir =
                    Files.createTempDirectory(Files.createDirectories(config.workRoot()), "index-" + commit.shortHex());
            run(id, sourceRoot.toAbsolutePath().normalize(), workDir);
            recorded = true;
        } catch (IOException | RuntimeException e) {
            store.failed(id, describe(e), clock.instant());
            recorded = true;
        } finally {
            if (!recorded) {
                store.failed(id, "aborted", clock.instant());
            }
            if (workDir != null) {
                deleteTree(workDir);
            }
        }
        return store.report(commit).orElseThrow();
    }

    private void run(long id, Path root, Path workDir) throws IOException {
        Map<String, RepoPath> sources = javaFiles(root);
        List<String> notes = new ArrayList<>();

        Classpath classpath = classpath(root, workDir, notes);
        Optional<Path> generated = generate(sources, classpath, workDir, notes);
        List<Path> files = new ArrayList<>();
        sources.keySet().forEach(p -> files.add(Path.of(p)));
        List<Path> generatedFiles = generated.map(JavaIndexer::javaFilesIn).orElse(List.of());
        files.addAll(generatedFiles);

        ResolutionStats stats = new ResolutionStats();
        FactExtractor extractor = new FactExtractor(stats, visitors);
        long heapPeak;
        int compileErrors;
        try (IndexWriter writer = new IndexWriter(dataSource, id);
                HeapPeak heap = HeapPeak.start()) {
            sources.values().forEach(writer::registerFile);
            JdtBatch.bind(files, classpath.jars(), config.javaRelease(), (file, unit) -> {
                RepoPath path = sources.get(file);
                if (path != null) {
                    extractor.extract(unit, path, read(Path.of(file)), writer);
                }
            });
            heapPeak = heap.peakBytes();
            writer.flush();
            compileErrors = writer.compileErrors();
        }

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
                        heapPeak > 0 ? OptionalLong.of(heapPeak) : OptionalLong.empty()),
                clock.instant());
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
