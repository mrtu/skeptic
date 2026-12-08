package dev.joao.skeptic.findings.internal.anchors;

import dev.joao.skeptic.core.git.DiffSource;
import dev.joao.skeptic.core.git.FileDiff;
import dev.joao.skeptic.core.git.GitObjects;
import dev.joao.skeptic.core.git.LineMapper;
import dev.joao.skeptic.core.git.PrDiff;
import dev.joao.skeptic.core.model.Anchor;
import dev.joao.skeptic.core.model.AnchorRole;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.LineRange;
import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.model.Side;
import dev.joao.skeptic.findings.anchors.AnchorService;
import dev.joao.skeptic.findings.anchors.AnchorStatus;
import dev.joao.skeptic.findings.anchors.DerivedAnchor;
import dev.joao.skeptic.findings.anchors.Heads;
import dev.joao.skeptic.findings.anchors.LocationResult;
import dev.joao.skeptic.findings.anchors.LocationResult.Placed;
import dev.joao.skeptic.findings.anchors.LocationResult.Placement;
import dev.joao.skeptic.findings.anchors.PathResolution;
import dev.joao.skeptic.findings.anchors.RemappedAnchor;
import dev.joao.skeptic.findings.anchors.WhereAnchors;
import dev.joao.skeptic.findings.anchors.WhereAnchors.Basis;
import dev.joao.skeptic.findings.anchors.WhereLocation;
import dev.joao.skeptic.reviewfile.Finding;
import dev.joao.skeptic.reviewfile.LogEntry;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

/** Reads git through the three ports and stores nothing. */
public final class AnchorServiceImpl implements AnchorService {
    private final GitObjects git;
    private final DiffSource diffs;
    private final LineMapper mapper;

    public AnchorServiceImpl(GitObjects git, DiffSource diffs, LineMapper mapper) {
        this.git = git;
        this.diffs = diffs;
        this.mapper = mapper;
    }

    @Override
    public Optional<LogEntry> lastChange(Finding finding, List<LogEntry> log, Optional<Finding> previous) {
        return CarryForward.lastChange(finding, log, previous);
    }

    @Override
    public WhereAnchors anchorFromFile(Finding finding, List<LogEntry> log, Optional<Finding> previous, Heads current) {
        List<WhereLocation> locations =
                finding.where().map(WhereLocation::parse).orElse(List.of());
        Basis basis = Basis.CURRENT_HEAD;
        CommitSha writtenAt = current.head();
        Optional<LogEntry> entry = lastChange(finding, log, previous);
        // The entry's sha is a 6-40 digit prefix: one of the current head needs no lookup
        if (entry.isPresent() && !current.head().hex().startsWith(entry.get().sha())) {
            Optional<CommitSha> head = resolve(entry.get().sha());
            basis = head.isPresent() ? Basis.LOG_ENTRY : Basis.ENTRY_NOT_FOUND;
            writtenAt = head.orElse(current.head());
        }
        if (locations.isEmpty()) {
            return new WhereAnchors(basis, writtenAt, List.of());
        }
        Optional<PrDiff> older = Optional.empty();
        if (basis == Basis.LOG_ENTRY) {
            try {
                older = Optional.of(diffs.diff(current.mergeBase(), writtenAt));
            } catch (IllegalArgumentException unrelated) {
                // The entry's head shares no history with the merge-base: read at the current head
                basis = Basis.ENTRY_NOT_FOUND;
                writtenAt = current.head();
            }
        }
        PrDiff diff = older.isPresent() ? older.get() : diffs.diff(current.mergeBase(), current.head());
        List<LocationResult> results = new ArrayList<>();
        for (WhereLocation location : locations) {
            results.add(place(location, diff, writtenAt, basis == Basis.LOG_ENTRY, current));
        }
        return new WhereAnchors(basis, writtenAt, withPrimary(results));
    }

    private Optional<CommitSha> resolve(String sha) {
        try {
            return git.resolve(sha);
        } catch (IllegalArgumentException refused) {
            return Optional.empty();
        }
    }

    private LocationResult place(
            WhereLocation location, PrDiff diff, CommitSha writtenAt, boolean carried, Heads current) {
        List<RepoPath> changed = diff.files().stream().map(FileDiff::path).toList();
        Set<RepoPath> deleted = diff.files().stream()
                .filter(f -> f.headPath().isEmpty())
                .map(FileDiff::path)
                .collect(Collectors.toSet());
        PathResolution resolution = PathResolution.within(location.path(), changed);
        if (resolution instanceof PathResolution.Absent && location.path().contains("/")) {
            // A full path to a file the PR does not change, cited as context
            RepoPath path = RepoPath.of(location.path());
            if (git.blobSize(writtenAt, path).isPresent()) {
                resolution = new PathResolution.Resolved(path);
            }
        }
        if (!(resolution instanceof PathResolution.Resolved(RepoPath path))) {
            return new LocationResult(location, resolution, List.of());
        }
        Side side = deleted.contains(path) ? Side.BASE : Side.HEAD;
        CommitSha commit = side == Side.HEAD ? writtenAt : diff.mergeBase();
        List<String> text = git.blob(commit, path).map(AnchorServiceImpl::lines).orElse(List.of());
        List<Placed> placed = new ArrayList<>();
        for (LineRange range : location.lines()) {
            Optional<String> quoted = quote(text, range);
            if (quoted.isEmpty()) {
                placed.add(new Placed(range, Placement.PAST_END, Optional.empty()));
                continue;
            }
            Anchor anchor = new Anchor(commit, path, side, range, sha256(quoted.get()), AnchorRole.RELATED, true);
            if (!carried) {
                placed.add(new Placed(range, Placement.AT_HEAD, Optional.of(new DerivedAnchor(anchor, quoted.get()))));
                continue;
            }
            RemappedAnchor moved = remap(anchor, current);
            Placement placement = switch (moved.status()) {
                case MAPPED -> Placement.MAPPED;
                case MOVED -> Placement.MOVED;
                case LOST -> Placement.LOST;
            };
            placed.add(new Placed(range, placement, moved.after()));
        }
        return new LocationResult(location, resolution, placed);
    }

    /** Makes the first anchor, in {@code Where} order, the primary one. */
    private static List<LocationResult> withPrimary(List<LocationResult> results) {
        List<LocationResult> out = new ArrayList<>();
        boolean primaryGiven = false;
        for (LocationResult r : results) {
            List<Placed> lines = new ArrayList<>();
            for (Placed p : r.lines()) {
                if (!primaryGiven && p.anchor().isPresent()) {
                    primaryGiven = true;
                    DerivedAnchor d = p.anchor().get();
                    Anchor a = d.anchor();
                    Anchor primary = new Anchor(
                            a.commit(), a.path(), a.side(), a.lines(), a.quotedSha256(), AnchorRole.PRIMARY, true);
                    lines.add(new Placed(
                            p.written(), p.placement(), Optional.of(new DerivedAnchor(primary, d.quotedText()))));
                } else {
                    lines.add(p);
                }
            }
            out.add(new LocationResult(r.location(), r.resolution(), lines));
        }
        return out;
    }

    @Override
    public RemappedAnchor remap(Anchor anchor, Heads to) {
        CommitSha target = anchor.side() == Side.HEAD ? to.head() : to.mergeBase();
        Optional<LineMapper.MappedRange> mapped;
        if (anchor.commit().equals(target)) {
            mapped = Optional.of(new LineMapper.MappedRange(anchor.path(), anchor.lines()));
        } else {
            try {
                mapped = mapper.map(anchor.path(), anchor.lines(), anchor.commit(), target);
            } catch (IllegalArgumentException unknownCommit) {
                mapped = Optional.empty();
            }
        }
        if (mapped.isEmpty()) {
            return lost(anchor);
        }
        RepoPath path = mapped.get().path();
        LineRange range = mapped.get().lines();
        Optional<String> quoted = git.blob(target, path).flatMap(b -> quote(lines(b), range));
        if (quoted.isEmpty() || !sha256(quoted.get()).equals(anchor.quotedSha256())) {
            return lost(anchor);
        }
        boolean same = path.equals(anchor.path()) && range.equals(anchor.lines());
        boolean derived = anchor.derived() || !anchor.commit().equals(target);
        Anchor after = new Anchor(target, path, anchor.side(), range, anchor.quotedSha256(), anchor.role(), derived);
        return new RemappedAnchor(
                anchor,
                same ? AnchorStatus.MAPPED : AnchorStatus.MOVED,
                Optional.of(new DerivedAnchor(after, quoted.get())));
    }

    private static RemappedAnchor lost(Anchor anchor) {
        return new RemappedAnchor(anchor, AnchorStatus.LOST, Optional.empty());
    }

    @Override
    public <K> Map<K, List<RemappedAnchor>> remapAll(Map<K, List<Anchor>> anchors, Heads to) {
        Map<K, List<RemappedAnchor>> out = new LinkedHashMap<>();
        anchors.forEach((key, list) -> out.put(key, remap(list, to)));
        return out;
    }

    /** A file's lines. A final newline ends the last line rather than starting an empty one. */
    static List<String> lines(byte[] blob) {
        String content = new String(blob, StandardCharsets.UTF_8);
        if (content.isEmpty()) {
            return List.of();
        }
        List<String> lines = List.of(content.split("\n", -1));
        return content.endsWith("\n") ? lines.subList(0, lines.size() - 1) : lines;
    }

    /** The lines of {@code range} joined with {@code \n}, as the submission sink quotes them. */
    static Optional<String> quote(List<String> lines, LineRange range) {
        if (range.end() > lines.size()) {
            return Optional.empty();
        }
        return Optional.of(String.join("\n", lines.subList(range.start() - 1, range.end())));
    }

    static String sha256(String text) {
        try {
            return HexFormat.of()
                    .formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
