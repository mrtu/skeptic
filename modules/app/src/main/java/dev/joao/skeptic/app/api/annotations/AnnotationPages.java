package dev.joao.skeptic.app.api.annotations;

import dev.joao.skeptic.core.annotation.Annotation;
import dev.joao.skeptic.core.annotation.AnnotationBatch;
import dev.joao.skeptic.core.annotation.AnnotationKind;
import dev.joao.skeptic.core.annotation.AnnotationQuery;
import dev.joao.skeptic.core.annotation.AnnotationSource;
import dev.joao.skeptic.core.annotation.AnnotationTarget;
import dev.joao.skeptic.core.annotation.ResolvedRef;
import dev.joao.skeptic.core.code.CodeFacts;
import dev.joao.skeptic.core.git.ChangeType;
import dev.joao.skeptic.core.git.DiffSource;
import dev.joao.skeptic.core.git.FileDiff;
import dev.joao.skeptic.core.git.GitObjects;
import dev.joao.skeptic.core.git.LineMapper;
import dev.joao.skeptic.core.git.PrDiff;
import dev.joao.skeptic.core.model.CodeRef;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.model.Side;
import dev.joao.skeptic.core.model.SymbolId;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BiFunction;
import java.util.stream.Collectors;
import lombok.extern.slf4j.Slf4j;

/**
 * The annotation page ({@code docs/design/code-refs-and-annotations.md} §3.4): every provider asked, each target
 * resolved against the requested head, filtered, capped. Read-only: providers only read their stores.
 *
 * <ul>
 *   <li><b>Sources:</b> each provider whose kinds the query wants is listed with its state. One that throws is
 *       {@code FAILED} with its name and the exception's type, never an empty list and never a failed page.
 *   <li><b>Resolution:</b> a target a provider resolved (an anchor with a quoted hash, through the anchor service) is
 *       kept, any other goes through {@link RefResolver}. {@code inDiff} is set for every placed target from the PR's
 *       files at the head.
 *   <li><b>Paths:</b> an annotation is kept when a target's ref or its resolved place is in one of the files, so a
 *       symbol ref counts in the file of its declaration.
 *   <li><b>Cap:</b> at most {@value #ITEMS_MAX} items in provider order, the rest counted by kind in {@code cut}.
 *   <li><b>Cache:</b> each provider's resolved items are kept in memory by (provider, PR, head, merge-base, its
 *       version, the kind and source filters, the plan's renames, the index state of both commits), at most {@value
 *       #CACHE_MAX} entries. The {@code ETag} is a hash of the same keys for every provider, with the path filter.
 * </ul>
 */
@Slf4j
public final class AnnotationPages {

    /** The most items a page holds. */
    public static final int ITEMS_MAX = 5_000;

    /** The most provider answers kept resolved. */
    static final int CACHE_MAX = 128;

    /** What the page is asked for. */
    public record Request(
            PrNumber pr,
            CommitSha head,
            CommitSha mergeBase,
            Set<AnnotationKind> kinds,
            Set<AnnotationSource> sources,
            Set<RepoPath> paths) {
        public Request {
            kinds = Set.copyOf(kinds);
            sources = Set.copyOf(sources);
            paths = Set.copyOf(paths);
        }
    }

    /** One provider's state on the page. */
    public record SourceState(
            String source, Set<AnnotationKind> kinds, AnnotationBatch.State state, Optional<String> detail) {
        public SourceState {
            kinds = Set.copyOf(kinds);
        }
    }

    /** The page. {@code cut} counts by kind what the cap left out. */
    public record Page(
            PrNumber pr,
            CommitSha head,
            CommitSha mergeBase,
            List<Annotation> items,
            List<SourceState> sources,
            Map<AnnotationKind, Integer> cut) {
        public Page {
            items = List.copyOf(items);
            sources = List.copyOf(sources);
            cut = Map.copyOf(cut);
        }
    }

    private record CacheKey(String provider, PrNumber pr, CommitSha head, CommitSha mergeBase, String version) {}

    private record Answer(AnnotationBatch.State state, Optional<String> detail, List<Annotation> items) {}

    private final List<AnnotationSourceSpec> specs;
    private final RefResolver resolver;
    private final DiffSource diffs;
    private final CodeFacts facts;
    private final BiFunction<PrNumber, CommitSha, Map<SymbolId, SymbolId>> renames;
    private final AtomicLong failures = new AtomicLong();

    private final Map<CacheKey, Answer> cache = new LinkedHashMap<>(64, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<CacheKey, Answer> eldest) {
            return size() > CACHE_MAX;
        }
    };

    /**
     * @param renames a changed signature's base id and head id, from the plan of the head, empty without one
     */
    public AnnotationPages(
            List<AnnotationSourceSpec> specs,
            LineMapper lines,
            GitObjects git,
            DiffSource diffs,
            CodeFacts facts,
            BiFunction<PrNumber, CommitSha, Map<SymbolId, SymbolId>> renames) {
        this.specs = List.copyOf(specs);
        this.resolver = new RefResolver(lines, git, facts);
        this.diffs = diffs;
        this.facts = facts;
        this.renames = renames;
    }

    /** The providers' names, in page order. */
    public List<String> sources() {
        return specs.stream().map(s -> s.provider().name()).toList();
    }

    /** The page's {@code ETag}, quoted, from the providers' versions without reading their annotations. */
    public String etag(Request request) {
        Map<SymbolId, SymbolId> renamed = renamed(request);
        StringBuilder text = new StringBuilder()
                .append(request.pr().value())
                .append('|')
                .append(request.head().hex())
                .append('|')
                .append(request.mergeBase().hex())
                .append('|')
                .append(sorted(request.kinds().stream().map(AnnotationKind::key).collect(Collectors.toSet())))
                .append('|')
                .append(sorted(request.sources().stream().map(Enum::name).collect(Collectors.toSet())))
                .append('|')
                .append(sorted(request.paths().stream().map(RepoPath::value).collect(Collectors.toSet())))
                .append('|')
                .append(ITEMS_MAX);
        for (AnnotationSourceSpec spec : wanted(request)) {
            text.append('|').append(key(spec, request, renamed).version());
        }
        return "\"" + sha256(text.toString()).substring(0, 32) + "\"";
    }

    /** The page. */
    public Page page(Request request) {
        Map<SymbolId, SymbolId> renamed = renamed(request);
        DiffFiles changed = changedFiles(request);
        List<SourceState> states = new ArrayList<>();
        List<Annotation> all = new ArrayList<>();
        for (AnnotationSourceSpec spec : wanted(request)) {
            Answer answer = answer(spec, request, renamed, changed);
            states.add(
                    new SourceState(spec.provider().name(), spec.provider().kinds(), answer.state(), answer.detail()));
            answer.items().stream().filter(a -> inPaths(a, request.paths())).forEach(all::add);
        }
        Map<AnnotationKind, Integer> cut = new TreeMap<>();
        List<Annotation> items = all.size() > ITEMS_MAX ? all.subList(0, ITEMS_MAX) : all;
        for (Annotation a : all.subList(items.size(), all.size())) {
            cut.merge(a.kind(), 1, Integer::sum);
        }
        return new Page(request.pr(), request.head(), request.mergeBase(), items, states, cut);
    }

    private List<AnnotationSourceSpec> wanted(Request request) {
        return specs.stream()
                .filter(s -> request.kinds().isEmpty()
                        || s.provider().kinds().stream().anyMatch(request.kinds()::contains))
                .toList();
    }

    private Answer answer(
            AnnotationSourceSpec spec, Request request, Map<SymbolId, SymbolId> renamed, DiffFiles changed) {
        CacheKey key = key(spec, request, renamed);
        synchronized (cache) {
            Answer hit = cache.get(key);
            if (hit != null) {
                return hit;
            }
        }
        AnnotationQuery query = new AnnotationQuery(
                request.pr(), request.head(), request.mergeBase(), request.kinds(), request.sources(), Set.of());
        AnnotationBatch batch;
        try {
            batch = spec.provider().annotations(query);
        } catch (RuntimeException e) {
            log.warn(
                    "Annotation source {} failed for PR {}",
                    spec.provider().name(),
                    request.pr().value(),
                    e);
            return new Answer(
                    AnnotationBatch.State.FAILED,
                    Optional.of(Annotation.cut(
                            "Reading " + spec.provider().name() + " failed: "
                                    + e.getClass().getSimpleName(),
                            AnnotationBatch.DETAIL_MAX)),
                    List.of());
        }
        List<Annotation> resolved = new ArrayList<>(batch.items().size());
        for (Annotation a : batch.items()) {
            if (!spec.provider().kinds().contains(a.kind())) {
                continue;
            }
            resolved.add(resolve(a, request, renamed, changed));
        }
        Answer answer = new Answer(batch.state(), batch.detail(), List.copyOf(resolved));
        if (changed.known()) {
            synchronized (cache) {
                cache.put(key, answer);
            }
        }
        return answer;
    }

    private Annotation resolve(Annotation a, Request request, Map<SymbolId, SymbolId> renamed, DiffFiles changed) {
        List<AnnotationTarget> targets = new ArrayList<>(a.targets().size());
        for (AnnotationTarget t : a.targets()) {
            ResolvedRef r = t.resolved()
                    .orElseGet(() -> resolver.resolve(t.ref(), request.head(), request.mergeBase(), renamed));
            targets.add(t.withResolved(withInDiff(r, changed)));
        }
        return a.withTargets(targets);
    }

    private static ResolvedRef withInDiff(ResolvedRef r, DiffFiles changed) {
        if (r.at().isEmpty()) {
            return r;
        }
        CodeRef at = r.at().get();
        boolean inDiff = at.path().map(p -> changed.contains(at.side(), p)).orElse(false);
        return new ResolvedRef(r.state(), r.at(), inDiff, r.reason());
    }

    private static boolean inPaths(Annotation a, Set<RepoPath> paths) {
        if (paths.isEmpty()) {
            return true;
        }
        return a.targets().stream()
                .anyMatch(t -> t.ref().path().filter(paths::contains).isPresent()
                        || t.resolved()
                                .flatMap(ResolvedRef::at)
                                .flatMap(CodeRef::path)
                                .filter(paths::contains)
                                .isPresent());
    }

    private CacheKey key(AnnotationSourceSpec spec, Request request, Map<SymbolId, SymbolId> renamed) {
        String version;
        try {
            version = spec.version().of(request.pr(), request.head());
        } catch (RuntimeException e) {
            // A version that cannot be read matches nothing, so neither the cache nor a client's copy is trusted
            version = "unknown-" + failures.incrementAndGet() + "-" + System.nanoTime();
        }
        String full = version
                + "|k"
                + sorted(request.kinds().stream().map(AnnotationKind::key).collect(Collectors.toSet()))
                + "|s" + sorted(request.sources().stream().map(Enum::name).collect(Collectors.toSet()))
                + "|r" + renamed.hashCode()
                + "|i" + index(request.head()) + "," + index(request.mergeBase());
        return new CacheKey(spec.provider().name(), request.pr(), request.head(), request.mergeBase(), full);
    }

    private String index(CommitSha commit) {
        try {
            return facts.status(commit).map(s -> s.state() + ":" + s.run()).orElse("none");
        } catch (RuntimeException e) {
            return "busy-" + System.nanoTime();
        }
    }

    private Map<SymbolId, SymbolId> renamed(Request request) {
        try {
            return renames.apply(request.pr(), request.head());
        } catch (RuntimeException e) {
            log.warn("Renamed symbols of PR {} unavailable", request.pr().value(), e);
            return Map.of();
        }
    }

    /** The PR's files at the head on each side, for {@code inDiff}. Unknown when git could not diff. */
    private record DiffFiles(boolean known, Set<RepoPath> head, Set<RepoPath> base) {
        boolean contains(Side side, RepoPath path) {
            return side == Side.HEAD ? head.contains(path) : base.contains(path);
        }
    }

    private DiffFiles changedFiles(Request request) {
        try {
            PrDiff diff = diffs.diff(request.mergeBase(), request.head());
            Set<RepoPath> head = new HashSet<>();
            Set<RepoPath> base = new HashSet<>();
            for (FileDiff f : diff.files()) {
                if (f.change() != ChangeType.DELETED) {
                    f.headPath().ifPresent(head::add);
                }
                if (f.change() != ChangeType.ADDED) {
                    f.basePath().ifPresent(base::add);
                }
            }
            return new DiffFiles(true, Set.copyOf(head), Set.copyOf(base));
        } catch (RuntimeException e) {
            log.warn(
                    "The diff of PR {} at {} is unavailable",
                    request.pr().value(),
                    request.head().shortHex(),
                    e);
            return new DiffFiles(false, Set.of(), Set.of());
        }
    }

    private static String sorted(Set<String> values) {
        return String.join(",", new TreeSet<>(values));
    }

    private static String sha256(String text) {
        try {
            return HexFormat.of()
                    .formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
