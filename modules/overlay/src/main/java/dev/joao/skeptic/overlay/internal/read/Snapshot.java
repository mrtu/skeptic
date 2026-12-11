package dev.joao.skeptic.overlay.internal.read;

import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.overlay.internal.read.ModuleData.Entry;
import dev.joao.skeptic.overlay.internal.read.ModuleData.FindingData;
import dev.joao.skeptic.overlay.read.OverlayEvidence;
import dev.joao.skeptic.overlay.read.OverlayFinding;
import dev.joao.skeptic.overlay.read.OverlayStatus.LoadError;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * One immutable load of the overlay checkout. A reload builds a new one, so a query sees one state throughout.
 *
 * @param dirs the module directories the last walk found, to notice a module added or removed
 * @param walkedAt when the checkout was last walked for modules
 * @param stamps every file the load looked at, present or not, to notice a change without reading
 * @param cache the last good parse of each file, kept through a failed reload of that file
 * @param errors problems of this load
 * @param reloadError the last reload that failed as a whole, after which this state was kept
 * @param loadedAt when the modules were loaded, absent when nothing ever loaded
 * @param entriesByKey joinable entries by {@link EntryName#key()}, in module then file order
 * @param openFindingsByFile open findings by each file their evidence names, in module then file order
 */
public record Snapshot(
        List<ModuleData> modules,
        List<String> dirs,
        Instant walkedAt,
        Map<String, SafeFiles.Stamp> stamps,
        Map<String, Cached> cache,
        List<LoadError> errors,
        Optional<LoadError> reloadError,
        Optional<Instant> loadedAt,
        CommitInfo commit,
        Map<String, List<Located>> entriesByKey,
        Map<RepoPath, List<LocatedFinding>> openFindingsByFile) {
    public Snapshot {
        modules = List.copyOf(modules);
        dirs = List.copyOf(dirs);
        stamps = Map.copyOf(stamps);
        cache = Map.copyOf(cache);
        errors = List.copyOf(errors);
        entriesByKey = Map.copyOf(entriesByKey);
        openFindingsByFile = Map.copyOf(openFindingsByFile);
    }

    /**
     * A file's parse result, the problems found parsing it, and what it was read at.
     *
     * @param scope the scope path it was parsed against, since a module's paths depend on it
     */
    public record Cached(SafeFiles.Stamp stamp, String scope, Object value, List<LoadError> problems) {
        public Cached {
            problems = List.copyOf(problems);
        }
    }

    /** An overlay entry with its module. */
    public record Located(ModuleData module, Entry entry) {}

    /** An open finding with its module. */
    public record LocatedFinding(ModuleData module, FindingData finding) {}

    /**
     * The overlay commit and each module's own commit (overlay format P2).
     *
     * @param commit the root module's commit when there is one, the snapshot base the builder records. Otherwise the
     *     module commit that descends from every other, absent when there is none
     * @param byModule each module's own resolved {@code status.sourceHash}, which its notes are judged stale against.
     *     A module without one is missing
     * @param byHash every resolved hash, the modules' and the findings' own
     * @param issues modules whose {@code sourceHash} is missing or does not resolve
     * @param unresolved whether some module's {@code sourceHash} did not resolve, so it is worth retrying
     */
    public record CommitInfo(
            Optional<CommitSha> commit,
            Map<String, CommitSha> byModule,
            Map<String, CommitSha> byHash,
            List<String> issues,
            boolean unresolved) {
        public static final CommitInfo NONE = new CommitInfo(Optional.empty(), Map.of(), Map.of(), List.of(), false);

        public CommitInfo {
            byModule = Map.copyOf(byModule);
            byHash = Map.copyOf(byHash);
            issues = List.copyOf(issues);
        }

        /** The commit the module's notes were written at, empty when its {@code sourceHash} is missing or unknown. */
        public Optional<CommitSha> of(String module) {
            return Optional.ofNullable(byModule.get(module));
        }

        /** The commit a finding's evidence holds at: its own {@code sourceHash}, else its module's commit. */
        public Optional<CommitSha> of(String module, FindingData finding) {
            return finding.sourceHash().map(byHash::get).or(() -> of(module));
        }
    }

    public static Snapshot of(
            List<ModuleData> modules,
            List<String> dirs,
            Map<String, SafeFiles.Stamp> stamps,
            Map<String, Cached> cache,
            List<LoadError> errors,
            Instant loadedAt,
            CommitInfo commit) {
        Map<String, List<Located>> byKey = new LinkedHashMap<>();
        Map<RepoPath, List<LocatedFinding>> byFile = new LinkedHashMap<>();
        for (ModuleData m : modules) {
            for (Entry e : m.entries()) {
                e.name()
                        .ifPresent(n -> byKey.computeIfAbsent(n.key(), k -> new ArrayList<>())
                                .add(new Located(m, e)));
            }
            for (FindingData f : m.findings()) {
                if (!OverlayFinding.isOpen(f.status())) {
                    continue;
                }
                Set<RepoPath> files = new LinkedHashSet<>();
                f.evidence().stream().map(OverlayEvidence::file).forEach(files::add);
                for (RepoPath file : files) {
                    byFile.computeIfAbsent(file, k -> new ArrayList<>()).add(new LocatedFinding(m, f));
                }
            }
        }
        byKey.replaceAll((k, v) -> List.copyOf(v));
        byFile.replaceAll((k, v) -> List.copyOf(v));
        return new Snapshot(
                modules,
                dirs,
                loadedAt,
                stamps,
                cache,
                errors,
                Optional.empty(),
                Optional.of(loadedAt),
                commit,
                byKey,
                byFile);
    }

    /** Nothing loaded, with the reason. */
    public static Snapshot empty(Map<String, SafeFiles.Stamp> stamps, LoadError error, Instant now) {
        return new Snapshot(
                List.of(),
                List.of(),
                now,
                stamps,
                Map.of(),
                List.of(),
                Optional.of(error),
                Optional.empty(),
                CommitInfo.NONE,
                Map.of(),
                Map.of());
    }

    /**
     * The same modules after a reload that failed as a whole, with the stamps seen then, so the checkout coming back
     * is a change to load.
     */
    public Snapshot failedReload(Map<String, SafeFiles.Stamp> seen, LoadError error, Instant now) {
        return new Snapshot(
                modules,
                dirs,
                now,
                seen,
                cache,
                errors,
                Optional.of(error),
                loadedAt,
                commit,
                entriesByKey,
                openFindingsByFile);
    }

    public Snapshot withCommit(CommitInfo info) {
        return new Snapshot(
                modules,
                dirs,
                walkedAt,
                stamps,
                cache,
                errors,
                reloadError,
                loadedAt,
                info,
                entriesByKey,
                openFindingsByFile);
    }

    /** The same state, walked again at {@code now} and found to have the same modules. */
    public Snapshot walked(Instant now) {
        return new Snapshot(
                modules,
                dirs,
                now,
                stamps,
                cache,
                errors,
                reloadError,
                loadedAt,
                commit,
                entriesByKey,
                openFindingsByFile);
    }

    public Optional<ModuleData> module(String name) {
        return modules.stream().filter(m -> m.decl().name().equals(name)).findFirst();
    }

    /** The module with the longest scope path that is a prefix of the path. On a tie, the first in path order. */
    public Optional<ModuleData> moduleOf(RepoPath path) {
        Optional<ModuleData> best = Optional.empty();
        int bestLength = -1;
        for (ModuleData m : modules) {
            String scope = m.decl().scope();
            if (path.value().startsWith(scope) && scope.length() > bestLength) {
                best = Optional.of(m);
                bestLength = scope.length();
            }
        }
        return best;
    }

    /** Joinable entries of this key, in any module. */
    public List<Located> entries(String key) {
        return entriesByKey.getOrDefault(key, List.of());
    }

    /** The open findings whose evidence names this file, in any module. */
    public List<LocatedFinding> openFindings(RepoPath file) {
        return openFindingsByFile.getOrDefault(file, List.of());
    }
}
