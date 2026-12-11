package dev.joao.skeptic.app.api.annotations;

import com.fasterxml.jackson.annotation.JsonInclude;
import dev.joao.skeptic.core.annotation.Annotation;
import dev.joao.skeptic.core.annotation.AnnotationData;
import dev.joao.skeptic.core.annotation.AnnotationKind;
import dev.joao.skeptic.core.annotation.AnnotationProvenance;
import dev.joao.skeptic.core.annotation.AnnotationTarget;
import dev.joao.skeptic.core.annotation.ResolvedRef;
import dev.joao.skeptic.core.model.CodeRef;
import dev.joao.skeptic.core.model.FindingFileId;
import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.model.SymbolId;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * The contract's {@code AnnotationPage} and the schemas under it. Titles, excerpts and {@code by} are untrusted and
 * leave only as JSON strings, for the client to render as text.
 */
final class AnnotationJson {

    private AnnotationJson() {}

    /** The contract's {@code AnnotationPage}. */
    record PageJson(
            int pr,
            String head,
            String mergeBase,
            List<ItemJson> items,
            List<SourceJson> sources,
            Map<String, Integer> cut) {

        static PageJson of(AnnotationPages.Page page) {
            Map<String, Integer> cut = new LinkedHashMap<>();
            page.cut().forEach((kind, n) -> cut.put(kind.key(), n));
            return new PageJson(
                    page.pr().value(),
                    page.head().hex(),
                    page.mergeBase().hex(),
                    page.items().stream().map(ItemJson::of).toList(),
                    page.sources().stream().map(SourceJson::of).toList(),
                    cut);
        }
    }

    /** The contract's {@code AnnotationSourceState}. */
    @JsonInclude(JsonInclude.Include.NON_ABSENT)
    record SourceJson(String source, List<String> kinds, String state, Optional<String> detail) {
        static SourceJson of(AnnotationPages.SourceState s) {
            return new SourceJson(
                    s.source(),
                    s.kinds().stream().sorted().map(AnnotationKind::key).toList(),
                    s.state().name(),
                    s.detail());
        }
    }

    /** The contract's {@code Annotation}. */
    @JsonInclude(JsonInclude.Include.NON_ABSENT)
    record ItemJson(
            String id,
            String kind,
            String source,
            List<TargetJson> targets,
            String title,
            Optional<String> excerpt,
            StatusJson status,
            Map<String, Object> data,
            ProvenanceJson provenance,
            OwnerJson owner) {
        static ItemJson of(Annotation a) {
            return new ItemJson(
                    a.id(),
                    a.kind().key(),
                    a.source().name(),
                    a.targets().stream().map(TargetJson::of).toList(),
                    a.title(),
                    a.excerpt(),
                    new StatusJson(a.status().state(), a.status().tone().wire()),
                    AnnotationJson.data(a.data()),
                    ProvenanceJson.of(a.provenance()),
                    new OwnerJson(a.owner().kind(), a.owner().id()));
        }
    }

    /** The contract's {@code AnnotationTarget}. A target the page could not resolve says so. */
    record TargetJson(CodeRefJson ref, String role, ResolvedJson resolved) {
        static TargetJson of(AnnotationTarget t) {
            ResolvedRef r =
                    t.resolved().orElseGet(() -> ResolvedRef.unplaced(ResolvedRef.State.UNRESOLVED, "Not resolved"));
            return new TargetJson(CodeRefJson.of(t.ref()), t.role().name(), ResolvedJson.of(r));
        }
    }

    /** The contract's {@code ResolvedRef}. */
    @JsonInclude(JsonInclude.Include.NON_ABSENT)
    record ResolvedJson(String state, Optional<CodeRefJson> at, boolean inDiff, Optional<String> reason) {
        static ResolvedJson of(ResolvedRef r) {
            return new ResolvedJson(r.state().name(), r.at().map(CodeRefJson::of), r.inDiff(), r.reason());
        }
    }

    /** The contract's {@code CodeRef}: its text form and the same ref spelt out. */
    @JsonInclude(JsonInclude.Include.NON_ABSENT)
    record CodeRefJson(
            String text,
            String commit,
            String side,
            Optional<String> path,
            Optional<LinesJson> lines,
            Optional<String> symbol,
            Optional<String> callee) {
        static CodeRefJson of(CodeRef ref) {
            return new CodeRefJson(
                    ref.toString(),
                    ref.commit().hex(),
                    ref.side().name(),
                    ref.path().map(RepoPath::value),
                    ref.lines().map(l -> new LinesJson(l.start(), l.end())),
                    ref.symbol().map(SymbolId::value),
                    ref.callee().map(SymbolId::value));
        }
    }

    /** The contract's {@code LineRange}. */
    record LinesJson(int start, int end) {}

    /** The contract's {@code AnnotationStatus}. */
    record StatusJson(String state, String tone) {}

    /** The contract's {@code AnnotationOwner}. */
    record OwnerJson(String kind, String id) {}

    /** The contract's {@code AnnotationProvenance}. */
    @JsonInclude(JsonInclude.Include.NON_ABSENT)
    record ProvenanceJson(
            Optional<String> job, String commit, String at, Optional<String> by, Optional<String> outOfDate) {
        static ProvenanceJson of(AnnotationProvenance p) {
            return new ProvenanceJson(
                    p.job().map(j -> j.value()),
                    p.commit().hex(),
                    p.at().toString(),
                    p.by(),
                    p.outOfDate().map(Enum::name));
        }
    }

    /** The contract's {@code AnnotationData}, one shape per kind, {@code kind} its discriminator. */
    static Map<String, Object> data(AnnotationData data) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("kind", data.kind().key());
        switch (data) {
            case AnnotationData.Finding f -> {
                out.put("severity", f.severity().name());
                f.fileId().map(FindingFileId::toString).ifPresent(id -> out.put("fileId", id));
            }
            case AnnotationData.Hint h -> out.put("hint", h.hint().name());
            case AnnotationData.GithubThread t -> {
                out.put("resolved", t.resolved());
                out.put("outdated", t.outdated());
                out.put("comments", t.comments());
            }
            case AnnotationData.GraphNote g -> {
                out.put("note", g.note().name());
                g.confidence().ifPresent(c -> out.put("confidence", c.name()));
            }
            case AnnotationData.FlowStep s -> {
                out.put("step", s.step());
                out.put("computed", s.computed());
            }
            case AnnotationData.ImpactedPoint p -> {
                out.put("story", p.story());
                out.put("changeKinds", p.changeKinds());
            }
            case AnnotationData.StoryNode n -> {
                out.put("story", n.story());
                out.put("index", n.index());
                n.edge().ifPresent(e -> out.put("edge", e.name()));
            }
            case AnnotationData.StageNote n -> {
                out.put("story", n.story());
                out.put("order", n.order());
            }
            case AnnotationData.Signal s -> {
                out.put("signal", s.signal());
                out.put("weight", s.weight());
            }
            case AnnotationData.OverlayNote n -> {
                out.put("module", n.module());
                out.put("note", n.note());
                out.put("byName", n.byName());
            }
            case AnnotationData.OverlayFlag f -> {
                out.put("module", f.module());
                out.put("flag", f.flag());
            }
            case AnnotationData.ProposalEvidence e -> {
                out.put("proposal", e.proposal());
                out.put("proposalKind", e.proposalKind());
            }
        }
        return out;
    }
}
