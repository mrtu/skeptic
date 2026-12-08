package dev.joao.skeptic.findings.anchors;

import static dev.joao.skeptic.findings.anchors.AnchorRepo.CORE;
import static dev.joao.skeptic.findings.anchors.AnchorRepo.OLD;
import static dev.joao.skeptic.findings.anchors.AnchorRepo.RENAMED;
import static dev.joao.skeptic.findings.anchors.AnchorRepo.THING;
import static dev.joao.skeptic.findings.anchors.AnchorRepo.USER;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.joao.skeptic.core.git.LineMapper;
import dev.joao.skeptic.core.model.Anchor;
import dev.joao.skeptic.core.model.AnchorRole;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.LineRange;
import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.model.Side;
import dev.joao.skeptic.core.testing.InMemoryGit;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/** Remapping anchors from an old head to a new one: unchanged, shifted, deleted, renamed. */
class RemapTest {
    private final InMemoryGit git = AnchorRepo.git();
    private final AnchorService service = AnchorService.create(git, git, git);
    private final Heads h2 = new Heads(git.sha("h2"), git.sha("m0"));

    static String sha256(String text) {
        try {
            return HexFormat.of()
                    .formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private Anchor anchor(String commit, String path, Side side, LineRange lines, String text, AnchorRole role) {
        return new Anchor(git.sha(commit), RepoPath.of(path), side, lines, sha256(text), role, false);
    }

    @Test
    void unchangedLinesAreMapped() {
        Anchor before = anchor("h1", CORE, Side.HEAD, LineRange.of(1, 2), "core1\ncore2", AnchorRole.PRIMARY);

        RemappedAnchor r = service.remap(before, h2);

        assertThat(r.status()).isEqualTo(AnchorStatus.MAPPED);
        assertThat(r.before()).isEqualTo(before);
        Anchor after = r.after().orElseThrow().anchor();
        assertThat(after)
                .isEqualTo(new Anchor(
                        git.sha("h2"),
                        RepoPath.of(CORE),
                        Side.HEAD,
                        LineRange.of(1, 2),
                        before.quotedSha256(),
                        AnchorRole.PRIMARY,
                        true));
        assertThat(r.after().orElseThrow().quotedText()).isEqualTo("core1\ncore2");
    }

    @Test
    void shiftedLinesMove() {
        Anchor before = anchor("h1", USER, Side.HEAD, LineRange.of(5, 6), "user5\nuser6", AnchorRole.RELATED);

        RemappedAnchor r = service.remap(before, h2);

        assertThat(r.status()).isEqualTo(AnchorStatus.MOVED);
        Anchor after = r.after().orElseThrow().anchor();
        assertThat(after.lines()).isEqualTo(LineRange.of(8, 9));
        assertThat(after.path()).isEqualTo(RepoPath.of(USER));
        assertThat(after.role()).isEqualTo(AnchorRole.RELATED);
        assertThat(after.commit()).isEqualTo(git.sha("h2"));
        assertThat(after.derived()).isTrue();
    }

    @Test
    void anEditedLineIsLost() {
        Anchor before = anchor("h1", CORE, Side.HEAD, LineRange.of(6, 8), "core6\ncore7\ncore8", AnchorRole.PRIMARY);

        RemappedAnchor r = service.remap(before, h2);

        assertThat(r.status()).isEqualTo(AnchorStatus.LOST);
        assertThat(r.after()).isEmpty();
        assertThat(r.before()).isEqualTo(before);
    }

    @Test
    void aDeletedFileIsLost() {
        Anchor before = anchor("m0", OLD, Side.HEAD, LineRange.of(1, 1), "old1", AnchorRole.PRIMARY);

        assertThat(service.remap(before, new Heads(git.sha("h1"), git.sha("m0")))
                        .status())
                .isEqualTo(AnchorStatus.LOST);
    }

    @Test
    void aRenamedFileMovesToItsNewPath() {
        Anchor before = anchor("h1", THING, Side.HEAD, LineRange.of(2, 3), "thing2\nthing3", AnchorRole.PRIMARY);

        RemappedAnchor r = service.remap(before, h2);

        assertThat(r.status()).isEqualTo(AnchorStatus.MOVED);
        Anchor after = r.after().orElseThrow().anchor();
        assertThat(after.path()).isEqualTo(RepoPath.of(RENAMED));
        assertThat(after.lines()).isEqualTo(LineRange.of(2, 3));
    }

    @Test
    void baseAnchorsFollowTheMergeBase() {
        Anchor before = anchor("m0", OLD, Side.BASE, LineRange.of(2, 2), "old2", AnchorRole.PRIMARY);

        RemappedAnchor r = service.remap(before, new Heads(git.sha("r1"), git.sha("m1")));

        assertThat(r.status()).isEqualTo(AnchorStatus.MOVED);
        Anchor after = r.after().orElseThrow().anchor();
        assertThat(after.commit()).isEqualTo(git.sha("m1"));
        assertThat(after.side()).isEqualTo(Side.BASE);
        assertThat(after.lines()).isEqualTo(LineRange.line(3));
    }

    @Test
    void baseAnchorsStayWhenTheMergeBaseStays() {
        Anchor before = anchor("m0", OLD, Side.BASE, LineRange.of(2, 2), "old2", AnchorRole.PRIMARY);

        RemappedAnchor r = service.remap(before, h2);

        assertThat(r.status()).isEqualTo(AnchorStatus.MAPPED);
        assertThat(r.after().orElseThrow().anchor()).isEqualTo(before);
    }

    @Test
    void anAnchorAlreadyAtTheTargetKeepsItsDerivedFlag() {
        Anchor before = anchor("h2", USER, Side.HEAD, LineRange.of(1, 1), "top1", AnchorRole.PRIMARY);

        RemappedAnchor r = service.remap(before, h2);

        assertThat(r.status()).isEqualTo(AnchorStatus.MAPPED);
        assertThat(r.after().orElseThrow().anchor()).isEqualTo(before);
        assertThat(r.after().orElseThrow().anchor().derived()).isFalse();
    }

    @Test
    void anAnchorAlreadyAtTheTargetNeedsNoLineMapping() {
        LineMapper failing = (path, lines, from, to) -> {
            throw new AssertionError("no mapping expected");
        };
        AnchorService noMapping = AnchorService.create(git, git, failing);
        Anchor before = anchor("h2", USER, Side.HEAD, LineRange.of(1, 1), "top1", AnchorRole.PRIMARY);

        assertThat(noMapping.remap(before, h2).status()).isEqualTo(AnchorStatus.MAPPED);
    }

    @Test
    void textThatNoLongerMatchesItsHashIsLost() {
        Anchor stale = new Anchor(
                git.sha("h1"),
                RepoPath.of(CORE),
                Side.HEAD,
                LineRange.of(1, 2),
                sha256("something else"),
                AnchorRole.PRIMARY,
                false);

        assertThat(service.remap(stale, h2).status()).isEqualTo(AnchorStatus.LOST);
        assertThat(service.remap(stale, new Heads(git.sha("h1"), git.sha("m0"))).status())
                .isEqualTo(AnchorStatus.LOST);
    }

    @Test
    void anUnknownCommitIsLost() {
        Anchor unknown = new Anchor(
                CommitSha.of("0123456789abcdef0123456789abcdef01234567"),
                RepoPath.of(CORE),
                Side.HEAD,
                LineRange.of(1, 1),
                sha256("core1"),
                AnchorRole.PRIMARY,
                false);

        assertThat(service.remap(unknown, h2).status()).isEqualTo(AnchorStatus.LOST);
    }

    @Test
    void linesPastTheEndAtTheTargetAreLost() {
        Anchor past = anchor("h2", USER, Side.HEAD, LineRange.of(30, 30), "x", AnchorRole.PRIMARY);

        assertThat(service.remap(past, h2).status()).isEqualTo(AnchorStatus.LOST);
    }

    @Test
    void remapAllKeepsKeysOrderAndAnchorOrder() {
        Anchor mapped = anchor("h1", CORE, Side.HEAD, LineRange.of(1, 2), "core1\ncore2", AnchorRole.PRIMARY);
        Anchor moved = anchor("h1", USER, Side.HEAD, LineRange.of(5, 6), "user5\nuser6", AnchorRole.RELATED);
        Anchor lost = anchor("h1", CORE, Side.HEAD, LineRange.of(7, 7), "core7", AnchorRole.PRIMARY);
        Map<String, List<Anchor>> byFinding = new LinkedHashMap<>();
        byFinding.put("z-first", List.of(mapped, moved));
        byFinding.put("a-second", List.of(lost));
        byFinding.put("m-none", List.of());

        Map<String, List<RemappedAnchor>> out = service.remapAll(byFinding, h2);

        assertThat(out.keySet()).containsExactly("z-first", "a-second", "m-none");
        assertThat(out.get("z-first"))
                .extracting(RemappedAnchor::status)
                .containsExactly(AnchorStatus.MAPPED, AnchorStatus.MOVED);
        assertThat(out.get("a-second")).extracting(RemappedAnchor::status).containsExactly(AnchorStatus.LOST);
        assertThat(out.get("m-none")).isEmpty();
    }

    @Test
    void aLostAnchorHasNoTargetAndOthersHaveOne() {
        Anchor a = anchor("h1", CORE, Side.HEAD, LineRange.of(1, 1), "core1", AnchorRole.PRIMARY);
        DerivedAnchor d = new DerivedAnchor(a, "core1");
        assertThatThrownBy(() -> new RemappedAnchor(a, AnchorStatus.LOST, Optional.of(d)))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new RemappedAnchor(a, AnchorStatus.MAPPED, Optional.empty()))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new RemappedAnchor(a, AnchorStatus.MOVED, Optional.empty()))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
