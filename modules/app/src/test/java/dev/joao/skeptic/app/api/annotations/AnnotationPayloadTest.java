package dev.joao.skeptic.app.api.annotations;

import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.app.api.jobs.OpenApiContract;
import dev.joao.skeptic.core.annotation.Annotation;
import dev.joao.skeptic.core.annotation.AnnotationBatch;
import dev.joao.skeptic.core.annotation.AnnotationKind;
import dev.joao.skeptic.core.annotation.ResolvedRef;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.EnumSet;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.zip.GZIPOutputStream;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

/**
 * The page of {@link FortyFilePr}, a 40-file PR with every kind the page serves, at §3.4's estimated size: it holds
 * every kind, validates against the contract's {@code AnnotationPage}, and stays within the payload budget (about
 * 900 items, 400 KB of JSON, 60 KB gzipped in the estimate).
 */
class AnnotationPayloadTest {

    /** The most bytes of JSON the 40-file page may take. */
    static final int JSON_MAX = 1280 * 1024;

    /** The most bytes of gzipped JSON the 40-file page may take. */
    static final int GZIP_MAX = 64 * 1024;

    private static final JsonMapper JSON = JsonMapper.builder().build();

    static String json(AnnotationPages.Page page) {
        return JSON.writeValueAsString(AnnotationJson.PageJson.of(page));
    }

    static int gzipped(String json) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (GZIPOutputStream gzip = new GZIPOutputStream(out)) {
            gzip.write(json.getBytes(StandardCharsets.UTF_8));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return out.size();
    }

    @Test
    void theFortyFilePageHoldsEveryKindItsProvidersServe() {
        AnnotationPages.Page page = FortyFilePr.pages().page(FortyFilePr.request());

        Set<AnnotationKind> served = page.items().stream().map(Annotation::kind).collect(Collectors.toSet());
        assertThat(served)
                .containsExactlyInAnyOrderElementsOf(
                        EnumSet.complementOf(EnumSet.of(AnnotationKind.GRAPH_NOTE, AnnotationKind.STAGE_NOTE)));
        assertThat(page.sources())
                .extracting(AnnotationPages.SourceState::state)
                .containsExactly(
                        AnnotationBatch.State.OK,
                        AnnotationBatch.State.OK,
                        AnnotationBatch.State.OK,
                        AnnotationBatch.State.OK,
                        AnnotationBatch.State.OK,
                        AnnotationBatch.State.NOT_RUN,
                        AnnotationBatch.State.NOT_RUN);
        Map<AnnotationKind, Long> counts =
                page.items().stream().collect(Collectors.groupingBy(Annotation::kind, Collectors.counting()));
        assertThat(counts)
                .containsEntry(AnnotationKind.FINDING, 20L)
                .containsEntry(AnnotationKind.FLOW_STEP, 80L)
                .containsEntry(AnnotationKind.PROPOSAL_EVIDENCE, 6L)
                .containsEntry(AnnotationKind.HINT, 30L)
                .containsEntry(AnnotationKind.GITHUB_THREAD, 20L)
                .containsEntry(AnnotationKind.SIGNAL, 40L)
                .containsEntry(AnnotationKind.STORY_NODE, 300L)
                .containsEntry(AnnotationKind.IMPACTED_POINT, 100L);
        assertThat(page.items()).hasSizeGreaterThan(700);
        assertThat(page.items())
                .flatExtracting(Annotation::targets)
                .allSatisfy(t -> assertThat(t.resolved()).isPresent());
        assertThat(page.items())
                .flatExtracting(Annotation::targets)
                .extracting(t -> t.resolved().orElseThrow().state())
                .contains(ResolvedRef.State.CURRENT);
        assertThat(page.items())
                .flatExtracting(Annotation::targets)
                .filteredOn(t -> t.resolved().orElseThrow().state() == ResolvedRef.State.UNRESOLVED)
                .as("only symbols of the files the PR deletes have no declaration at the head")
                .isNotEmpty()
                .allSatisfy(
                        t -> assertThat(t.ref().symbol().orElseThrow().value()).matches(".*ExperimentService\\d*9#.*"));
    }

    @Test
    void theFortyFilePageValidatesAgainstTheContract() {
        String json = json(FortyFilePr.pages().page(FortyFilePr.request()));

        assertThat(OpenApiContract.get().validateSchema("AnnotationPage", json)).isEmpty();
    }

    @Test
    void theFortyFilePageStaysWithinThePayloadBudget() {
        String json = json(FortyFilePr.pages().page(FortyFilePr.request()));
        int bytes = json.getBytes(StandardCharsets.UTF_8).length;
        int gzip = gzipped(json);

        System.out.printf("40-file annotation page: %d bytes of JSON, %d gzipped%n", bytes, gzip);
        assertThat(bytes).as("JSON bytes of the 40-file page").isLessThanOrEqualTo(JSON_MAX);
        assertThat(gzip).as("gzipped bytes of the 40-file page").isLessThanOrEqualTo(GZIP_MAX);
    }

    @Test
    void oneFileOfTheFortyIsAFractionOfThePage() {
        AnnotationPages pages = FortyFilePr.pages();
        AnnotationPages.Request one = new AnnotationPages.Request(
                FortyFilePr.PR,
                FortyFilePr.HEAD,
                FortyFilePr.BASE,
                Set.of(),
                Set.of(),
                Set.of(dev.joao.skeptic.core.model.RepoPath.of(FortyFilePr.path(4))));

        int all = json(pages.page(FortyFilePr.request())).length();
        int file = json(pages.page(one)).length();

        assertThat(file).isPositive().isLessThan(all / 10);
    }
}
