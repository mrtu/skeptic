package dev.joao.skeptic.overlay.internal.propose;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The flows a module already has, from {@code meta.json} and {@code flows.json}, read defensively. */
class ExistingFlowsTest {
    @TempDir
    Path checkout;

    private void write(String relative, String content) throws IOException {
        Path file = checkout.resolve(relative);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
    }

    @Test
    void bothFilesOfAModule() throws IOException {
        write("m/.ai/meta.json", "{\"flows\": [{\"question\": \"q1?\", \"steps\": []}]}");
        write("m/.ai/flows.json", "{\"flows\": [{\"id\": \"FL-1\", \"name\": \"N\", \"question\": \"q2?\"}, 7]}");

        assertThat(ExistingFlows.of(checkout, "m"))
                .extracting(ExistingFlows.Flow::id, ExistingFlows.Flow::question)
                .containsExactly(
                        org.assertj.core.groups.Tuple.tuple(Optional.empty(), Optional.of("q1?")),
                        org.assertj.core.groups.Tuple.tuple(Optional.of("FL-1"), Optional.of("q2?")));
    }

    @Test
    void theRootModulesFiles() throws IOException {
        write(".ai/flows.json", "{\"flows\": [{\"id\": \"FL-2\"}]}");

        assertThat(ExistingFlows.of(checkout, "."))
                .extracting(ExistingFlows.Flow::id)
                .containsExactly(Optional.of("FL-2"));
    }

    @Test
    void aMalformedOrMissingFileHoldsNoFlows() throws IOException {
        write("m/.ai/meta.json", "{\"flows\": [");

        assertThat(ExistingFlows.of(checkout, "m")).isEmpty();
        assertThat(ExistingFlows.of(checkout, "none")).isEmpty();
    }

    @Test
    void aLinkOutOfTheCheckoutIsNotFollowed(@TempDir Path outside) throws IOException {
        Files.writeString(outside.resolve("flows.json"), "{\"flows\": [{\"id\": \"FL-3\"}]}");
        Files.createDirectories(checkout.resolve("m/.ai"));
        Files.createSymbolicLink(checkout.resolve("m/.ai/flows.json"), outside.resolve("flows.json"));

        assertThat(ExistingFlows.of(checkout, "m")).isEmpty();
    }

    @Test
    void textIsCleanedOfControlCharacters() throws IOException {
        write("m/.ai/flows.json", "{\"flows\": [{\"id\": \"FL-4\", \"question\": \"a\\u001b[31mb\\u202e?\"}]}");

        assertThat(ExistingFlows.of(checkout, "m"))
                .singleElement()
                .satisfies(f -> assertThat(f.question()).contains("a[31mb?"));
    }
}
