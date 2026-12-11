package dev.joao.skeptic.overlay.internal.read;

import dev.joao.skeptic.core.git.GitObjects;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.overlay.internal.read.ModuleData.Decl;
import dev.joao.skeptic.overlay.internal.read.ModuleData.Entry;
import dev.joao.skeptic.overlay.internal.read.ModuleData.FindingData;
import dev.joao.skeptic.overlay.internal.read.ModuleData.Meta;
import dev.joao.skeptic.overlay.internal.read.ModuleData.RawQuestion;
import dev.joao.skeptic.overlay.internal.read.ModuleData.SurfaceData;
import dev.joao.skeptic.overlay.internal.read.Snapshot.Cached;
import dev.joao.skeptic.overlay.internal.read.Snapshot.CommitInfo;
import dev.joao.skeptic.overlay.read.OverlayLimits;
import dev.joao.skeptic.overlay.read.OverlayQuestion;
import dev.joao.skeptic.overlay.read.OverlayStatus.LoadError;
import java.io.IOException;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Consumer;

/**
 * Loads the overlay checkout into a {@link Snapshot} (overlay format §1): walks for module directories, then reads
 * each module's {@code .ai/meta.json} for its scope, then its other files with paths resolved against that scope. A
 * file that fails is skipped with an error, or keeps its last good parse when there is one. When the checkout can't be
 * walked, the previous snapshot is kept as a whole.
 */
public final class OverlayLoader {
    /** The status error's file when the checkout as a whole fails. */
    public static final String CHECKOUT = ".";

    static final String META = "meta.json";
    static final String GLOBAL_INDEX = "global-index.yaml";

    private final SafeFiles files;
    private final OverlayParser parser;
    private final OverlayLimits limits;
    private final GitObjects git;

    public OverlayLoader(SafeFiles files, OverlayLimits limits, GitObjects git) {
        this.files = files;
        this.parser = new OverlayParser(limits.maxEntriesPerFile(), limits.maxNoteChars());
        this.limits = limits;
        this.git = git;
    }

    /** Stamps of every file the snapshot depends on, now. Reads no content. */
    public Map<String, SafeFiles.Stamp> stamps(Snapshot snapshot) {
        Map<String, SafeFiles.Stamp> now = new HashMap<>();
        for (String path : snapshot.stamps().keySet()) {
            now.put(path, files.stamp(path));
        }
        return now;
    }

    /** The module directories in the checkout now, or empty when it can't be walked. */
    public Optional<ModuleWalk.Found> walk() {
        if (!files.rootExists()) {
            return Optional.empty();
        }
        try {
            return Optional.of(ModuleWalk.walk(files.root().toRealPath(), limits.maxWalkDirectories()));
        } catch (IOException | RuntimeException e) {
            return Optional.empty();
        }
    }

    public Snapshot load(Optional<Snapshot> previous, Instant now) {
        Optional<ModuleWalk.Found> found = walk();
        if (found.isEmpty()) {
            LoadError error = new LoadError(
                    CHECKOUT,
                    files.rootExists()
                            ? "the overlay checkout " + files.root() + " can't be walked"
                            : "the overlay checkout " + files.root() + " is not a directory");
            return previous.filter(p -> p.loadedAt().isPresent())
                    .map(p -> p.failedReload(stamps(p), error, now))
                    .orElseGet(() -> Snapshot.empty(Map.of(), error, now));
        }
        List<LoadError> errors = new ArrayList<>();
        List<String> dirs = found.get().dirs();
        if (!found.get().complete()) {
            errors.add(new LoadError(
                    CHECKOUT,
                    "the walk stopped after " + limits.maxWalkDirectories() + " directories, modules may be missing"));
        }
        if (dirs.size() > limits.maxModules()) {
            errors.add(new LoadError(
                    CHECKOUT,
                    (dirs.size() - limits.maxModules()) + " modules past the limit of " + limits.maxModules()
                            + " are ignored, from " + dirs.get(limits.maxModules())));
            dirs = dirs.subList(0, limits.maxModules());
        }
        Map<String, Cached> oldCache = previous.map(Snapshot::cache).orElse(Map.of());
        Load load = new Load(oldCache, errors);
        List<ModuleData> modules = new ArrayList<>();
        Map<String, String> byScope = new HashMap<>();
        for (String dir : dirs) {
            ModuleData m = module(dir, load);
            String first = byScope.putIfAbsent(m.decl().scope(), m.decl().name());
            if (first != null) {
                errors.add(new LoadError(
                        m.decl().aiFile(META), "the same scope path as module " + first + ", which owns its files"));
            }
            modules.add(m);
        }
        return Snapshot.of(modules, found.get().dirs(), load.stamps, load.cache, errors, now, commit(modules));
    }

    /** What one load has gathered so far, and taken against the total bounds. */
    private static final class Load {
        private final Map<String, Cached> oldCache;
        private final List<LoadError> errors;
        private final Map<String, Cached> cache = new HashMap<>();
        private final Map<String, SafeFiles.Stamp> stamps = new LinkedHashMap<>();
        private final Map<Path, String> realFiles = new HashMap<>();
        private long bytes;
        private int entries;

        Load(Map<String, Cached> oldCache, List<LoadError> errors) {
            this.oldCache = oldCache;
            this.errors = errors;
        }
    }

    private ModuleData module(String dir, Load load) {
        Decl bare = new Decl(dir.isEmpty() ? "." : dir, dir, dir.isEmpty() ? "" : dir + "/");
        String metaPath = bare.aiFile(META);
        Meta meta = read(metaPath, "", load, (b, p) -> List.of(parser.meta(b, p))).stream()
                .flatMap(List::stream)
                .map(Meta.class::cast)
                .findFirst()
                .orElse(Meta.NONE);
        Optional<String> declared = meta.scopePath().flatMap(ModulePaths::scope);
        if (meta.scopePath().isPresent() && declared.isEmpty()) {
            load.errors.add(
                    new LoadError(metaPath, "scope.path is not a path in the repository, the directory is used"));
        }
        Decl decl = new Decl(bare.name(), dir, declared.orElse(bare.scope()));
        String scope = decl.scope();
        List<Entry> entries = list(read(decl.aiFile("index.json"), scope, load, (b, p) -> parser.index(b, scope, p)));
        List<FindingData> findings =
                list(read(decl.aiFile("findings.json"), scope, load, (b, p) -> parser.findings(b, scope, p)));
        List<SurfaceData> surfaces = list(
                read(decl.aiFile("surfaces.json"), scope, load, (b, p) -> parser.surfaces(b, decl.name(), scope, p)));
        List<String> deps = list(read(decl.aiFile("deps.json"), scope, load, parser::dependencies));
        List<RawQuestion> handWritten = list(read(decl.aiFile(GLOBAL_INDEX), "", load, parser::globalIndexQuestions));
        List<OverlayQuestion> questions = new ArrayList<>();
        meta.questions().forEach(q -> questions.add(question(q, scope, META)));
        handWritten.forEach(q -> questions.add(question(q, "", GLOBAL_INDEX)));
        return new ModuleData(decl, meta, entries, findings, surfaces, deps, questions);
    }

    private static OverlayQuestion question(RawQuestion q, String scope, String source) {
        List<String> files = q.files().stream()
                .flatMap(f -> ModulePaths.questionFile(scope, f).stream())
                .toList();
        return new OverlayQuestion(q.question(), files, source);
    }

    @SuppressWarnings("unchecked")
    private static <T> List<T> list(Optional<List<?>> parsed) {
        return parsed.map(l -> (List<T>) l).orElse(List.of());
    }

    /** A parse of one file, given its bytes and a consumer of its problems. */
    @FunctionalInterface
    private interface Parse {
        List<?> apply(byte[] bytes, Consumer<String> problems);
    }

    /**
     * One file of a module: its parse, the cached one when unchanged, or empty when it is missing, refused, past a
     * total bound, or fails with no last good parse. A file missing from {@code .ai/} is no error: real modules lack
     * some of them.
     */
    private Optional<List<?>> read(String path, String scope, Load load, Parse parse) {
        SafeFiles.Stamp stamp = files.stamp(path);
        load.stamps.put(path, stamp);
        if (stamp.equals(SafeFiles.Stamp.ABSENT)) {
            return Optional.empty();
        }
        Optional<Path> real = files.realPath(path);
        if (real.isPresent()) {
            String first = load.realFiles.putIfAbsent(real.get(), path);
            if (first != null) {
                load.errors.add(new LoadError(path, "the same file as " + first + ", skipped"));
                return Optional.empty();
            }
        }
        if (load.bytes + stamp.size() > limits.maxTotalBytes()) {
            load.errors.add(new LoadError(
                    path, "past the total of " + limits.maxTotalBytes() + " bytes for all files, skipped"));
            return Optional.empty();
        }
        Optional<Cached> parsed = parsed(path, scope, stamp, load, parse);
        if (parsed.isEmpty()) {
            return Optional.empty();
        }
        List<?> value = (List<?>) parsed.get().value();
        int entries = entries(value);
        if (load.entries + entries > limits.maxTotalEntries()) {
            load.errors.add(new LoadError(
                    path, "past the total of " + limits.maxTotalEntries() + " entries for all files, skipped"));
            return Optional.empty();
        }
        load.bytes += stamp.size();
        load.entries += entries;
        load.cache.put(path, parsed.get());
        return Optional.of(value);
    }

    /** The file's parse, the cached one when unchanged, or the last good one when it now fails. */
    private Optional<Cached> parsed(String path, String scope, SafeFiles.Stamp stamp, Load load, Parse parse) {
        Optional<Cached> old = Optional.ofNullable(load.oldCache.get(path));
        if (old.isPresent()
                && old.get().stamp().equals(stamp)
                && old.get().scope().equals(scope)) {
            load.errors.addAll(old.get().problems());
            return old;
        }
        List<LoadError> fileErrors = new ArrayList<>();
        String failure;
        switch (files.read(path)) {
            case SafeFiles.Missing _ -> {
                return Optional.empty();
            }
            case SafeFiles.Refused r -> failure = r.reason();
            case SafeFiles.Content c -> {
                try {
                    List<?> value = parse.apply(c.bytes(), p -> fileErrors.add(new LoadError(path, p)));
                    load.errors.addAll(fileErrors);
                    return Optional.of(new Cached(stamp, scope, value, fileErrors));
                } catch (OverlayParser.MalformedFileException e) {
                    failure = e.reason();
                }
            }
        }
        if (old.isPresent() && old.get().scope().equals(scope)) {
            load.errors.add(new LoadError(path, failure + ", the last good version is kept"));
            return old;
        }
        load.errors.add(new LoadError(path, failure + ", skipped"));
        return Optional.empty();
    }

    /** The entries a parse holds: list items, with each entry's flags, finding's evidence and question's files. */
    private static int entries(List<?> list) {
        int n = list.size();
        for (Object item : list) {
            n += switch (item) {
                case Entry e -> e.flags().size();
                case FindingData f -> f.evidence().size();
                case RawQuestion q -> q.files().size();
                case Meta m -> entries(m.questions());
                default -> 0;
            };
        }
        return n;
    }

    /**
     * The overlay commit and each module's own (overlay format P2): each module's {@code status.sourceHash} and each
     * finding's own {@code sourceHash}, resolved in Skeptic's clone, each distinct hash once and only as a commit
     * ({@code <hash>^{commit}}), never as a tree or blob. The overlay commit is the root module's, the snapshot base,
     * or else the one module commit every other is an ancestor of.
     */
    public CommitInfo commit(List<ModuleData> modules) {
        Map<String, Optional<CommitSha>> resolved = new HashMap<>();
        Map<String, CommitSha> byModule = new LinkedHashMap<>();
        List<String> issues = new ArrayList<>();
        boolean unresolved = false;
        for (ModuleData m : modules) {
            String name = m.decl().name();
            Optional<String> hash = m.meta().sourceHash();
            if (hash.isEmpty()) {
                issues.add("module " + name + ": no status.sourceHash, so its notes are stale");
                continue;
            }
            Optional<CommitSha> commit = resolved.computeIfAbsent(hash.get(), this::resolveCommit);
            if (commit.isEmpty()) {
                unresolved = true;
                issues.add("module " + name + ": sourceHash " + hash.get() + " is not in Skeptic's clone");
            } else {
                byModule.put(name, commit.get());
            }
            for (FindingData f : m.findings()) {
                f.sourceHash().ifPresent(h -> resolved.computeIfAbsent(h, this::resolveCommit));
            }
        }
        Map<String, CommitSha> byHash = new HashMap<>();
        resolved.forEach((h, c) -> c.ifPresent(sha -> byHash.put(h, sha)));
        Optional<CommitSha> overall = Optional.ofNullable(byModule.get(".")).or(() -> newest(byModule));
        return new CommitInfo(overall, byModule, byHash, issues, unresolved);
    }

    /** The commit every other one is an ancestor of, or empty when there is none or git can't tell. */
    private Optional<CommitSha> newest(Map<String, CommitSha> byModule) {
        List<CommitSha> distinct = byModule.values().stream().distinct().toList();
        try {
            return distinct.stream()
                    .filter(c -> distinct.stream().allMatch(o -> o.equals(c) || git.isAncestor(o, c)))
                    .findFirst();
        } catch (RuntimeException e) {
            return Optional.empty();
        }
    }

    private Optional<CommitSha> resolveCommit(String hash) {
        try {
            return git.resolve(hash + "^{commit}");
        } catch (RuntimeException e) {
            return Optional.empty();
        }
    }
}
