package dev.joao.skeptic.ai.stream;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/** Verify fixtures contain no personal data. */
class RedactionTest {

    private static final Pattern USER_PATH = Pattern.compile("/Users/[^/]+");
    private static final Pattern EMAIL = Pattern.compile("[a-zA-Z0-9._%+-]+@[a-zA-Z0-9.-]+\\.[a-zA-Z]{2,}");

    @Test
    void noRealPathsInFixtures() throws Exception {
        List<String> violations = new ArrayList<>();

        try (Stream<Path> paths = Files.list(fixtureDir())) {
            paths.filter(p -> p.getFileName().toString().endsWith(".jsonl")).forEach(fixture -> {
                try {
                    List<String> lines = Files.readAllLines(fixture);
                    for (int i = 0; i < lines.size(); i++) {
                        String line = lines.get(i);
                        if (USER_PATH.matcher(line).find()) {
                            violations.add(fixture.getFileName() + ":" + (i + 1) + " contains /Users/ path");
                        }
                    }
                } catch (Exception e) {
                    fail("Failed to read " + fixture + ": " + e.getMessage());
                }
            });
        }

        if (!violations.isEmpty()) {
            fail("Found real paths in fixtures:\n" + String.join("\n", violations));
        }
    }

    @Test
    void noEmailsInFixtures() throws Exception {
        List<String> violations = new ArrayList<>();

        try (Stream<Path> paths = Files.list(fixtureDir())) {
            paths.filter(p -> p.getFileName().toString().endsWith(".jsonl")).forEach(fixture -> {
                try {
                    List<String> lines = Files.readAllLines(fixture);
                    for (int i = 0; i < lines.size(); i++) {
                        String line = lines.get(i);
                        // Allow technical identifiers like "plugin@source"
                        if (EMAIL.matcher(line).find()
                                && !line.contains("@builtin")
                                && !line.contains("@claude-plugins-official")) {
                            violations.add(fixture.getFileName() + ":" + (i + 1) + " contains email-like pattern");
                        }
                    }
                } catch (Exception e) {
                    fail("Failed to read " + fixture + ": " + e.getMessage());
                }
            });
        }

        if (!violations.isEmpty()) {
            fail("Found emails in fixtures:\n" + String.join("\n", violations));
        }
    }

    @Test
    void noModelProseOrLocalNamesInFixtures() throws Exception {
        List<String> violations = new ArrayList<>();
        try (Stream<Path> paths = Files.list(fixtureDir())) {
            for (Path fixture :
                    paths.filter(p -> p.toString().endsWith(".jsonl")).toList()) {
                String text = Files.readString(fixture);
                if (text.contains("worktree") || text.matches("(?s).*agent-a[0-9a-f]{8,}.*")) {
                    violations.add(fixture.getFileName() + " names a local worktree");
                }
                try (Stream<StreamEvent> events = StreamParsers.create().parse(fixture)) {
                    events.filter(e -> e instanceof AssistantMessageEvent)
                            .flatMap(e -> ((AssistantMessageEvent) e).content().stream())
                            .filter(b -> b instanceof AssistantMessageEvent.TextBlock)
                            .map(b -> ((AssistantMessageEvent.TextBlock) b).text())
                            .filter(t -> !t.equals("[redacted model text]"))
                            .forEach(t -> violations.add(fixture.getFileName() + " has model prose: " + t));
                }
            }
        }
        assertTrue(violations.isEmpty(), String.join("\n", violations));
    }

    private static Path fixtureDir() {
        Path current = Path.of(".").toAbsolutePath().normalize();
        while (current != null) {
            Path candidate = current.resolve("fixtures/stream-json");
            if (Files.isDirectory(candidate)) {
                return candidate;
            }
            current = current.getParent();
        }
        throw new IllegalStateException("fixtures/stream-json not found");
    }
}
