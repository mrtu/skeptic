package dev.joao.skeptic.overlay.internal.read;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class SafeFilesTest {
    @TempDir
    Path temp;

    private Path root;
    private SafeFiles files;

    @BeforeEach
    void setUp() throws IOException {
        root = Files.createDirectories(temp.resolve("root"));
        Files.writeString(root.resolve("a.json"), "12345");
        Files.writeString(temp.resolve("secret.txt"), "outside");
        files = new SafeFiles(root, 10);
    }

    private static String text(SafeFiles.Read read) {
        assertThat(read).isInstanceOf(SafeFiles.Content.class);
        return new String(((SafeFiles.Content) read).bytes(), StandardCharsets.UTF_8);
    }

    @Test
    void readsAFileUnderTheRoot() {
        assertThat(text(files.read("a.json"))).isEqualTo("12345");
        assertThat(files.rootExists()).isTrue();
    }

    @Test
    void aMissingFileIsMissing() {
        assertThat(files.read("nope.json")).isInstanceOf(SafeFiles.Missing.class);
        assertThat(files.stamp("nope.json")).isEqualTo(SafeFiles.Stamp.ABSENT);
    }

    @Test
    void refusesPathsThatAreNotRelative() {
        assertThat(files.read("../secret.txt")).isEqualTo(new SafeFiles.Refused("not a relative path"));
        assertThat(files.read("/etc/hosts")).isEqualTo(new SafeFiles.Refused("not a relative path"));
        assertThat(files.read("")).isEqualTo(new SafeFiles.Refused("not a relative path"));
        assertThat(files.stamp("../secret.txt").state()).isEqualTo("refused:not a relative path");
    }

    @Test
    void refusesALinkOutOfTheRoot() throws IOException {
        Files.createSymbolicLink(root.resolve("link.json"), temp.resolve("secret.txt"));
        assertThat(files.read("link.json")).isEqualTo(new SafeFiles.Refused("a link out of the overlay checkout"));
        assertThat(files.stamp("link.json").state()).isEqualTo("refused:a link out of the overlay checkout");
    }

    @Test
    void refusesAFileUnderADirectoryLinkedOutOfTheRoot() throws IOException {
        Files.createSymbolicLink(root.resolve("dir"), temp);
        assertThat(files.read("dir/secret.txt")).isEqualTo(new SafeFiles.Refused("a link out of the overlay checkout"));
    }

    @Test
    void followsALinkInsideTheRoot() throws IOException {
        Files.createSymbolicLink(root.resolve("link.json"), root.resolve("a.json"));
        assertThat(text(files.read("link.json"))).isEqualTo("12345");
    }

    @Test
    void refusesADanglingLink() throws IOException {
        Files.createSymbolicLink(root.resolve("dangling.json"), root.resolve("gone.json"));
        assertThat(files.read("dangling.json")).isEqualTo(new SafeFiles.Refused("a link that leads nowhere"));
    }

    @Test
    void refusesADirectory() throws IOException {
        Files.createDirectories(root.resolve("sub"));
        assertThat(files.read("sub")).isEqualTo(new SafeFiles.Refused("not a regular file"));
        assertThat(files.stamp("sub").state()).isEqualTo("refused");
    }

    @Test
    void refusesAFileOverTheLimitButTakesOneAtIt() throws IOException {
        Files.writeString(root.resolve("ten.json"), "0123456789");
        Files.writeString(root.resolve("eleven.json"), "0123456789x");
        assertThat(text(files.read("ten.json"))).hasSize(10);
        assertThat(files.read("eleven.json")).isEqualTo(new SafeFiles.Refused("larger than 10 bytes"));
        assertThat(files.stamp("eleven.json").state()).isEqualTo("refused");
        assertThat(files.stamp("eleven.json").size()).isEqualTo(11);
    }

    @Test
    void aStampChangesWithTheModificationTimeOrSize() throws IOException {
        SafeFiles.Stamp before = files.stamp("a.json");
        assertThat(before.state()).isEqualTo("file");
        assertThat(before.size()).isEqualTo(5);
        Files.setLastModifiedTime(root.resolve("a.json"), FileTime.fromMillis(before.modified() + 5_000));
        SafeFiles.Stamp touched = files.stamp("a.json");
        assertThat(touched).isNotEqualTo(before);
        assertThat(touched.modified()).isEqualTo(before.modified() + 5_000);
        Files.writeString(root.resolve("a.json"), "123456");
        Files.setLastModifiedTime(root.resolve("a.json"), FileTime.fromMillis(touched.modified()));
        assertThat(files.stamp("a.json")).isNotEqualTo(touched);
    }

    @Test
    void aMissingRootIsNoRoot() {
        assertThat(new SafeFiles(temp.resolve("none"), 10).rootExists()).isFalse();
        assertThat(new SafeFiles(temp.resolve("none"), 10).read("a.json")).isInstanceOf(SafeFiles.Missing.class);
    }
}
