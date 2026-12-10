package dev.joao.skeptic.overlay.internal.read;

import dev.joao.skeptic.core.git.GitObjects;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.overlay.internal.read.ModuleData.Decl;
import dev.joao.skeptic.overlay.internal.read.ModuleData.Entry;
import dev.joao.skeptic.overlay.internal.read.ModuleData.FindingData;
import dev.joao.skeptic.overlay.internal.read.ModuleData.Meta;
import dev.joao.skeptic.overlay.internal.read.ModuleData.SurfaceData;
import dev.joao.skeptic.overlay.internal.read.Snapshot.Cached;
import dev.joao.skeptic.overlay.internal.read.Snapshot.CommitInfo;
import dev.joao.skeptic.overlay.read.OverlayLimits;
import dev.joao.skeptic.overlay.read.OverlayStatus.LoadError;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Consumer;

/**
 * Loads the overlay checkout into a {@link Snapshot}: {@code global-index.yaml}, then each module's five files from
 * {@code <dir>/.ai/}, or from {@code <dir>/} when the {@code .ai/} one is missing. A file that fails is skipped with an
 * error, or keeps its last good parse when there is one. When {@code global-index.yaml} fails, the previous snapshot
 * is kept as a whole.
 */
public final class OverlayLoader {
    public static final String GLOBAL_INDEX = "global-index.yaml";
    static final List<String> FILES = List.of("meta", "index", "findings", "surfaces", "deps");

    private final SafeFiles files;
    private final OverlayParser parser;
    private final OverlayLimits limits;
    private final GitObjects git;

    private final Runnable afterGlobalIndexRead;

    public OverlayLoader(SafeFiles files, OverlayLimits limits, GitObjects git) {
        this(files, limits, git, () -> {});
    }

    /** For tests: {@code afterGlobalIndexRead} runs between reading {@code global-index.yaml} and parsing it. */
    OverlayLoader(SafeFiles files, OverlayLimits limits, GitObjects git, Runnable afterGlobalIndexRead) {
        this.files = files;
        this.parser = new OverlayParser(limits.maxEntriesPerFile(), limits.maxNoteChars());
        this.limits = limits;
        this.git = git;
        this.afterGlobalIndexRead = afterGlobalIndexRead;
    }

    /** Stamps of every file the snapshot depends on, now. Reads no content. */
    public Map<String, SafeFiles.Stamp> stamps(Snapshot snapshot) {
        Map<String, SafeFiles.Stamp> now = new HashMap<>();
        for (String path : snapshot.stamps().keySet()) {
            now.put(path, files.stamp(path));
        }
        now.putIfAbsent(GLOBAL_INDEX, files.stamp(GLOBAL_INDEX));
        return now;
    }

    public Snapshot load(Optional<Snapshot> previous, Instant now) {
        Map<String, SafeFiles.Stamp> stamps = new LinkedHashMap<>();
        stamps.put(GLOBAL_INDEX, files.stamp(GLOBAL_INDEX));
        List<LoadError> errors = new ArrayList<>();
        List<Decl> decls;
        SafeFiles.Read read = files.rootExists()
                ? files.read(GLOBAL_INDEX)
                : new SafeFiles.Refused("the overlay checkout " + files.root() + " is not a directory");
        afterGlobalIndexRead.run();
        try {
            decls = switch (read) {
                case SafeFiles.Missing _ -> throw new OverlayParser.MalformedFileException("missing");
                case SafeFiles.Refused r -> throw new OverlayParser.MalformedFileException(r.reason());
                case SafeFiles.Content c ->
                    parser.globalIndex(
                            c.bytes(),
                            limits.maxModules(),
                            problem -> errors.add(new LoadError(GLOBAL_INDEX, problem)));
            };
        } catch (OverlayParser.MalformedFileException e) {
            LoadError error = new LoadError(GLOBAL_INDEX, e.reason());
            SafeFiles.Stamp beforeRead = stamps.get(GLOBAL_INDEX);
            return previous.filter(p -> p.loadedAt().isPresent())
                    .map(p -> {
                        // The stamp from before the read: a file completed since is still a change to load
                        Map<String, SafeFiles.Stamp> seen = stamps(p);
                        seen.put(GLOBAL_INDEX, beforeRead);
                        return p.failedReload(seen, error);
                    })
                    .orElseGet(() -> Snapshot.empty(stamps, error));
        }
        Map<String, Cached> oldCache = previous.map(Snapshot::cache).orElse(Map.of());
        Map<String, Cached> cache = new HashMap<>();
        List<ModuleData> modules = new ArrayList<>();
        Totals totals = new Totals();
        Set<String> dirs = new HashSet<>();
        OverlayParser.Tally sharedDir =
                new OverlayParser.Tally("modules name a directory another module has, and are ignored");
        for (Decl decl : decls) {
            if (!dirs.add(decl.dir())) {
                sharedDir.add(decl.name());
                continue;
            }
            modules.add(module(decl, oldCache, cache, stamps, errors, totals));
        }
        sharedDir.report(problem -> errors.add(new LoadError(GLOBAL_INDEX, problem)));
        return Snapshot.of(modules, stamps, cache, errors, now, commit(modules));
    }

    /** What one load has taken so far, against the total bounds, and the real files it has read. */
    private static final class Totals {
        private final Map<Path, String> realFiles = new HashMap<>();
        private long bytes;
        private int entries;
    }

    private ModuleData module(
            Decl decl,
            Map<String, Cached> oldCache,
            Map<String, Cached> cache,
            Map<String, SafeFiles.Stamp> stamps,
            List<LoadError> errors,
            Totals totals) {
        Map<String, Object> parts = new HashMap<>();
        for (String name : FILES) {
            String preferred = decl.dir() + "/.ai/" + name + ".json";
            String fallback = decl.dir() + "/" + name + ".json";
            SafeFiles.Stamp preferredStamp = files.stamp(preferred);
            stamps.put(preferred, preferredStamp);
            String path = preferred;
            SafeFiles.Stamp stamp = preferredStamp;
            if (preferredStamp.equals(SafeFiles.Stamp.ABSENT)) {
                stamp = files.stamp(fallback);
                stamps.put(fallback, stamp);
                path = fallback;
            }
            if (stamp.equals(SafeFiles.Stamp.ABSENT)) {
                if (name.equals("meta") || name.equals("index")) {
                    errors.add(new LoadError(preferred, "missing"));
                }
                continue;
            }
            Optional<Path> real = files.realPath(path);
            if (real.isPresent()) {
                String first = totals.realFiles.putIfAbsent(real.get(), path);
                if (first != null) {
                    errors.add(new LoadError(path, "the same file as " + first + ", skipped"));
                    continue;
                }
            }
            if (totals.bytes + stamp.size() > limits.maxTotalBytes()) {
                errors.add(new LoadError(
                        path, "past the total of " + limits.maxTotalBytes() + " bytes for all files, skipped"));
                continue;
            }
            Optional<Cached> parsed = parse(decl, name, path, stamp, oldCache, errors);
            if (parsed.isEmpty()) {
                continue;
            }
            int entries = entries(parsed.get().value());
            if (totals.entries + entries > limits.maxTotalEntries()) {
                errors.add(new LoadError(
                        path, "past the total of " + limits.maxTotalEntries() + " entries for all files, skipped"));
                continue;
            }
            totals.bytes += stamp.size();
            totals.entries += entries;
            cache.put(preferred, parsed.get());
            parts.put(name, parsed.get().value());
        }
        return new ModuleData(
                decl,
                part(parts, "meta", Meta.class).orElse(Meta.NONE),
                listPart(parts, "index", Entry.class),
                listPart(parts, "findings", FindingData.class),
                listPart(parts, "surfaces", SurfaceData.class),
                listPart(parts, "deps", String.class));
    }

    /** The file's parse, the cached one when unchanged, or the last good one when it now fails. */
    private Optional<Cached> parse(
            Decl decl,
            String name,
            String path,
            SafeFiles.Stamp stamp,
            Map<String, Cached> oldCache,
            List<LoadError> errors) {
        String cacheKey = decl.dir() + "/.ai/" + name + ".json";
        Optional<Cached> old = Optional.ofNullable(oldCache.get(cacheKey));
        if (old.isPresent() && old.get().stamp().equals(stamp)) {
            errors.addAll(old.get().problems());
            return old;
        }
        List<LoadError> fileErrors = new ArrayList<>();
        Consumer<String> problems = p -> fileErrors.add(new LoadError(path, p));
        String failure;
        switch (files.read(path)) {
            case SafeFiles.Missing _ -> {
                return Optional.empty();
            }
            case SafeFiles.Refused r -> failure = r.reason();
            case SafeFiles.Content c -> {
                try {
                    Object value = parsePart(name, c.bytes(), decl.name(), problems);
                    errors.addAll(fileErrors);
                    return Optional.of(new Cached(stamp, value, fileErrors));
                } catch (OverlayParser.MalformedFileException e) {
                    failure = e.reason();
                }
            }
        }
        if (old.isPresent()) {
            errors.add(new LoadError(path, failure + ", the last good version is kept"));
            return old;
        }
        errors.add(new LoadError(path, failure + ", skipped"));
        return Optional.empty();
    }

    private Object parsePart(String name, byte[] bytes, String module, Consumer<String> problems) {
        return switch (name) {
            case "meta" -> parser.meta(bytes, problems);
            case "index" -> parser.index(bytes, problems);
            case "findings" -> parser.findings(bytes, problems);
            case "surfaces" -> parser.surfaces(bytes, module, problems);
            case "deps" -> parser.dependencies(bytes, problems);
            default -> throw new IllegalArgumentException("unknown overlay file " + name);
        };
    }

    /** The entries a parse holds: list items, with each symbol's flags and each finding's evidence. */
    private static int entries(Object value) {
        if (!(value instanceof List<?> list)) {
            return 0;
        }
        int n = list.size();
        for (Object item : list) {
            if (item instanceof Entry e) {
                n += e.flags().size();
            } else if (item instanceof FindingData f) {
                n += f.evidence().size();
            }
        }
        return n;
    }

    private static <T> Optional<T> part(Map<String, Object> parts, String name, Class<T> type) {
        return Optional.ofNullable(parts.get(name)).filter(type::isInstance).map(type::cast);
    }

    private static <T> List<T> listPart(Map<String, Object> parts, String name, Class<T> type) {
        Object value = parts.get(name);
        if (!(value instanceof List<?> list)) {
            return List.of();
        }
        return list.stream().filter(type::isInstance).map(type::cast).toList();
    }

    /**
     * The overlay commit: the modules' {@code sourceHash} resolved in Skeptic's clone, the most common one winning
     * (the first listed on a tie), and each module's own. Each distinct hash is resolved once, and only as a commit
     * ({@code <hash>^{commit}}), never as a tree or blob. Modules that disagree or do not resolve are reported.
     */
    public CommitInfo commit(List<ModuleData> modules) {
        Map<CommitSha, List<String>> byCommit = new LinkedHashMap<>();
        Map<String, CommitSha> byModule = new LinkedHashMap<>();
        Map<String, Optional<CommitSha>> resolvedHashes = new HashMap<>();
        List<String> issues = new ArrayList<>();
        Map<String, String> hashes = new LinkedHashMap<>();
        boolean unresolved = false;
        for (ModuleData m : modules) {
            Optional<String> hash = m.meta().sourceHash();
            if (hash.isEmpty()) {
                continue;
            }
            hashes.put(m.decl().name(), hash.get());
            Optional<CommitSha> resolved = resolvedHashes.computeIfAbsent(hash.get(), this::resolveCommit);
            if (resolved.isEmpty()) {
                unresolved = true;
                issues.add("module " + m.decl().name() + ": sourceHash " + hash.get() + " is not in Skeptic's clone");
            } else {
                byModule.put(m.decl().name(), resolved.get());
                byCommit.computeIfAbsent(resolved.get(), c -> new ArrayList<>())
                        .add(m.decl().name());
            }
        }
        Optional<CommitSha> winner = byCommit.entrySet().stream()
                .reduce((a, b) -> b.getValue().size() > a.getValue().size() ? b : a)
                .map(Map.Entry::getKey);
        winner.ifPresent(w -> byCommit.forEach((commit, names) -> {
            if (!commit.equals(w)) {
                names.forEach(n -> issues.add("module " + n + ": sourceHash " + hashes.get(n)
                        + " is not the overlay commit " + w.shortHex() + " that most modules have"));
            }
        }));
        return new CommitInfo(winner, byModule, issues, unresolved);
    }

    private Optional<CommitSha> resolveCommit(String hash) {
        try {
            return git.resolve(hash + "^{commit}");
        } catch (RuntimeException e) {
            return Optional.empty();
        }
    }
}
