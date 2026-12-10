package dev.joao.skeptic.overlay.internal.read;

import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.overlay.internal.read.ModuleData.Entry;
import dev.joao.skeptic.overlay.internal.read.ModuleData.FindingData;
import dev.joao.skeptic.overlay.read.OverlayFinding;
import dev.joao.skeptic.overlay.read.OverlayStatus.LoadError;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * One immutable load of the overlay checkout. A reload builds a new one, so a query sees one state throughout.
 *
 * @param stamps every file the load looked at, present or not, to notice a change without reading
 * @param cache the last good parse of each file, kept through a failed reload of that file
 * @param errors problems of this load, one per file
 * @param reloadError the last reload that failed as a whole, after which this state was kept
 * @param loadedAt when the modules were loaded, absent when nothing ever loaded
 * @param entriesByKey entries by {@link OverlaySymbolName#key()}, in module then file order
 * @param openFindingsByKey open findings naming a symbol, by the key of that symbol's name, in module then file order,
 *     so joining them to an entry looks at the findings of its name only
 */
public record Snapshot(
        List<ModuleData> modules,
        Map<String, SafeFiles.Stamp> stamps,
        Map<String, Cached> cache,
        List<LoadError> errors,
        Optional<LoadError> reloadError,
        Optional<Instant> loadedAt,
        CommitInfo commit,
        Map<String, List<Located>> entriesByKey,
        Map<String, List<LocatedFinding>> openFindingsByKey) {
    public Snapshot {
        modules = List.copyOf(modules);
        stamps = Map.copyOf(stamps);
        cache = Map.copyOf(cache);
        errors = List.copyOf(errors);
        entriesByKey = Map.copyOf(entriesByKey);
        openFindingsByKey = Map.copyOf(openFindingsByKey);
    }

    /** A file's parse result, the problems found parsing it, and the stamp it was read at. */
    public record Cached(SafeFiles.Stamp stamp, Object value, List<LoadError> problems) {
        public Cached {
            problems = List.copyOf(problems);
        }
    }

    /** An overlay entry with its module. */
    public record Located(ModuleData module, Entry entry) {}

    /** An open finding with its module and the parsed name of the symbol it names. */
    public record LocatedFinding(ModuleData module, FindingData finding, OverlaySymbolName name) {}

    /**
     * The overlay commit, each module's own commit, and the modules that disagree with the overlay commit.
     *
     * @param commit the commit most modules' {@code sourceHash} resolves to
     * @param byModule each module's own resolved {@code sourceHash}, which its notes are judged stale against. A
     *     module without one is missing
     * @param unresolved whether some module's {@code sourceHash} did not resolve, so it is worth retrying
     */
    public record CommitInfo(
            Optional<CommitSha> commit, Map<String, CommitSha> byModule, List<String> issues, boolean unresolved) {
        public static final CommitInfo NONE = new CommitInfo(Optional.empty(), Map.of(), List.of(), false);

        public CommitInfo {
            byModule = Map.copyOf(byModule);
            issues = List.copyOf(issues);
        }

        /** The commit the module's notes were written at, empty when its {@code sourceHash} is missing or unknown. */
        public Optional<CommitSha> of(String module) {
            return Optional.ofNullable(byModule.get(module));
        }
    }

    public static Snapshot of(
            List<ModuleData> modules,
            Map<String, SafeFiles.Stamp> stamps,
            Map<String, Cached> cache,
            List<LoadError> errors,
            Instant loadedAt,
            CommitInfo commit) {
        Map<String, List<Located>> byKey = new LinkedHashMap<>();
        for (ModuleData m : modules) {
            for (Entry e : m.entries()) {
                byKey.computeIfAbsent(e.name().key(), k -> new ArrayList<>()).add(new Located(m, e));
            }
        }
        byKey.replaceAll((k, v) -> List.copyOf(v));
        Map<String, List<LocatedFinding>> findingsByKey = new LinkedHashMap<>();
        for (ModuleData m : modules) {
            for (FindingData f : m.findings()) {
                if (OverlayFinding.isOpen(f.status())) {
                    f.symbol()
                            .flatMap(OverlaySymbolName::parse)
                            .ifPresent(n -> findingsByKey
                                    .computeIfAbsent(n.key(), k -> new ArrayList<>())
                                    .add(new LocatedFinding(m, f, n)));
                }
            }
        }
        findingsByKey.replaceAll((k, v) -> List.copyOf(v));
        return new Snapshot(
                modules, stamps, cache, errors, Optional.empty(), Optional.of(loadedAt), commit, byKey, findingsByKey);
    }

    /** Nothing loaded, with the reason. */
    public static Snapshot empty(Map<String, SafeFiles.Stamp> stamps, LoadError error) {
        return new Snapshot(
                List.of(),
                stamps,
                Map.of(),
                List.of(),
                Optional.of(error),
                Optional.empty(),
                CommitInfo.NONE,
                Map.of(),
                Map.of());
    }

    /** The same modules after a reload that failed, with new stamps so it is not retried until a file changes. */
    public Snapshot failedReload(Map<String, SafeFiles.Stamp> newStamps, LoadError error) {
        return new Snapshot(
                modules,
                newStamps,
                cache,
                errors,
                Optional.of(error),
                loadedAt,
                commit,
                entriesByKey,
                openFindingsByKey);
    }

    public Snapshot withCommit(CommitInfo info) {
        return new Snapshot(
                modules, stamps, cache, errors, reloadError, loadedAt, info, entriesByKey, openFindingsByKey);
    }

    public Optional<ModuleData> module(String name) {
        return modules.stream().filter(m -> m.decl().name().equals(name)).findFirst();
    }

    /** The module with the longest scope path that is a prefix of the path. On a tie, the first listed. */
    public Optional<ModuleData> moduleOf(RepoPath path) {
        Optional<ModuleData> best = Optional.empty();
        int bestLength = -1;
        for (ModuleData m : modules) {
            for (String scope : m.decl().scopes()) {
                if (path.value().startsWith(scope) && scope.length() > bestLength) {
                    best = Optional.of(m);
                    bestLength = scope.length();
                }
            }
        }
        return best;
    }

    public List<Located> entries(String key) {
        return entriesByKey.getOrDefault(key, List.of());
    }

    /** The open findings naming a symbol of this key, in any module. */
    public List<LocatedFinding> openFindings(String key) {
        return openFindingsByKey.getOrDefault(key, List.of());
    }
}
