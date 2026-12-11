package dev.joao.skeptic.overlay.internal.propose;

import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.overlay.propose.CheckoutHead;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The overlay checkout's head, read from {@code .git} as files. */
class GitHeadFileTest {
    static final String SHA = "0123456789abcdef0123456789abcdef01234567";

    @TempDir
    Path checkout;

    private void write(String relative, String content) throws IOException {
        Path file = checkout.resolve(relative);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
    }

    private CheckoutHead head() {
        return CheckoutHead.of(checkout);
    }

    @Test
    void aDetachedHead() throws IOException {
        write(".git/HEAD", SHA + "\n");

        assertThat(head().head()).contains(CommitSha.of(SHA));
    }

    @Test
    void aBranchThroughItsLooseRef() throws IOException {
        write(".git/HEAD", "ref: refs/heads/master\n");
        write(".git/refs/heads/master", SHA + "\n");

        assertThat(head().head()).contains(CommitSha.of(SHA));
    }

    @Test
    void aBranchThroughPackedRefs() throws IOException {
        write(".git/HEAD", "ref: refs/heads/master\n");
        write(
                ".git/packed-refs",
                "# pack-refs with: peeled\n" + "f".repeat(40) + " refs/heads/other\n" + SHA + " refs/heads/master\n");

        assertThat(head().head()).contains(CommitSha.of(SHA));
    }

    @Test
    void nothingWithoutAGitDirectory() {
        assertThat(head().head()).isEmpty();
    }

    @Test
    void nothingForGarbageOrARefLeavingTheDirectory() throws IOException {
        write(".git/HEAD", "not a ref\n");
        assertThat(head().head()).isEmpty();

        write(".git/HEAD", "ref: refs/../../escape\n");
        write("escape", SHA);
        assertThat(head().head()).isEmpty();

        write(".git/HEAD", "ref: refs/heads/master\n");
        write(".git/refs/heads/master", "short\n");
        assertThat(head().head()).isEmpty();
    }

    @Test
    void anAbbreviatedOrUpperCaseShaIsNoHead() throws IOException {
        write(".git/HEAD", SHA.substring(0, 12));
        assertThat(head().head()).isEmpty();

        write(".git/HEAD", SHA.toUpperCase(java.util.Locale.ROOT));
        assertThat(head().head()).isEmpty();
    }
}
