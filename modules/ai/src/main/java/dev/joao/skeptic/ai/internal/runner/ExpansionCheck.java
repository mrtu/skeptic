package dev.joao.skeptic.ai.internal.runner;

import dev.joao.skeptic.ai.stream.StartupAssertions.AssertionFailure;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.stream.Stream;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * Checks the expanded skill text (DESIGN §7.6).
 *
 * <p>Real {@code claude} 2.1.322 does not put the expansion in stream-json. It writes it to the session
 * transcript {@code <config>/projects/<cwd slug>/<session>.jsonl} as a user message that starts
 * {@code Base directory for this skill: <dir>} (AI-4 probe). The base directory proves which copy loaded:
 * the bundled {@code code-review} skill is listed in {@code system/init} even when the copy is missing, so
 * the {@code skills} array alone can't tell them apart.
 */
public final class ExpansionCheck {
    static final String BASE_PREFIX = "Base directory for this skill: ";
    private static final ObjectMapper JSON = new ObjectMapper();

    private ExpansionCheck() {}

    /** The expansion text from the session transcript, if it has been written yet. */
    public static Optional<String> find(Path configDir, String sessionId) {
        Path projects = configDir.resolve("projects");
        if (!Files.isDirectory(projects) || sessionId.isEmpty() || sessionId.contains("/")) {
            return Optional.empty();
        }
        List<Path> transcripts;
        try (Stream<Path> dirs = Files.list(projects)) {
            transcripts = dirs.map(d -> d.resolve(sessionId + ".jsonl"))
                    .filter(Files::isRegularFile)
                    .toList();
        } catch (IOException e) {
            return Optional.empty();
        }
        for (Path transcript : transcripts) {
            List<String> lines;
            try {
                lines = Files.readAllLines(transcript, StandardCharsets.UTF_8);
            } catch (IOException e) {
                continue;
            }
            for (String line : lines) {
                Optional<String> text = expansionIn(line);
                if (text.isPresent()) {
                    return text;
                }
            }
        }
        return Optional.empty();
    }

    private static Optional<String> expansionIn(String line) {
        JsonNode node;
        try {
            node = JSON.readTree(line);
        } catch (JacksonException e) {
            return Optional.empty();
        }
        if (!"user".equals(node.path("type").asString(""))) {
            return Optional.empty();
        }
        JsonNode content = node.path("message").path("content");
        List<String> texts = new ArrayList<>();
        if (content.isString()) {
            texts.add(content.asString());
        } else if (content.isArray()) {
            for (JsonNode block : content) {
                if ("text".equals(block.path("type").asString(""))) {
                    texts.add(block.path("text").asString(""));
                }
            }
        }
        return texts.stream().filter(t -> t.startsWith(BASE_PREFIX)).findFirst();
    }

    /**
     * Checks an expansion: loaded from {@code expectedSkillDir}, carrying the version line if one is
     * expected, and not the {@code not-a-pr} fallback.
     */
    public static List<AssertionFailure> evaluate(String text, Path expectedSkillDir, Optional<String> version) {
        List<AssertionFailure> failures = new ArrayList<>();
        String firstLine = text.lines().findFirst().orElse("");
        String base = firstLine.startsWith(BASE_PREFIX)
                ? firstLine.substring(BASE_PREFIX.length()).strip()
                : "";
        if (!samePath(base, expectedSkillDir)) {
            failures.add(new AssertionFailure(
                    "WRONG_SKILL_COPY",
                    "Skill expanded from '" + base + "', expected the run's copy at " + expectedSkillDir));
        }
        // The skill's "## Input" section holds the preamble in a code fence: its output is either the
        // pr_context.sh report, whose first line is "# PR #<n> Review - ...", or the single line "not-a-pr".
        // PR text (title, body, threads) comes later in that output, so only these positions are trusted.
        List<String> lines = text.lines().toList();
        int input = lines.indexOf("## Input");
        int fence = -1;
        for (int i = input + 1; input >= 0 && i < lines.size(); i++) {
            if (lines.get(i).strip().equals("```")) {
                fence = i;
                break;
            }
        }
        if (fence < 0 || fence + 1 >= lines.size()) {
            failures.add(new AssertionFailure(
                    "PREAMBLE_NOT_FOUND", "No preamble fence under '## Input' in the expanded skill text"));
            return failures;
        }
        String skillText = String.join("\n", lines.subList(0, fence));
        version.ifPresent(v -> {
            if (!skillText.contains("Skill version: " + v)) {
                failures.add(new AssertionFailure(
                        "SKILL_VERSION_MISMATCH", "Expanded skill text has no 'Skill version: " + v + "'"));
            }
        });
        // Only the first line of the fence, and only the two shapes the preamble prints (SKL-1): "not-a-pr" when
        // the argument isn't a PR number, "not-a-pr: <reason>" when pr_context.sh fails. Trailing whitespace (a CR)
        // is ignored, leading text is not, so "# PR #1 Review - not-a-pr: x" never matches
        String first = lines.get(fence + 1).stripTrailing();
        if (first.equals(NOT_A_PR)) {
            failures.add(new AssertionFailure("NOT_A_PR", "The skill's preamble fell back to not-a-pr"));
        } else if (first.startsWith(NOT_A_PR + ": ")) {
            failures.add(new AssertionFailure(
                    "NOT_A_PR",
                    "The skill's preamble fell back to not-a-pr: " + reason(first.substring(NOT_A_PR.length() + 2))));
        }
        return failures;
    }

    static final String NOT_A_PR = "not-a-pr";

    /** The most of a preamble reason a failure message keeps. */
    static final int MAX_REASON = 200;

    /** The reason with control characters removed, cut to {@link #MAX_REASON} characters. */
    static String reason(String raw) {
        StringBuilder out = new StringBuilder();
        raw.codePoints()
                .filter(c -> !Character.isISOControl(c)
                        && Character.getType(c) != Character.FORMAT
                        && Character.getType(c) != Character.LINE_SEPARATOR
                        && Character.getType(c) != Character.PARAGRAPH_SEPARATOR)
                .forEach(out::appendCodePoint);
        String cleaned = out.toString().strip();
        if (cleaned.length() <= MAX_REASON) {
            return cleaned;
        }
        int end = MAX_REASON;
        if (Character.isHighSurrogate(cleaned.charAt(end - 1))) {
            end--;
        }
        return cleaned.substring(0, end);
    }

    private static boolean samePath(String reported, Path expected) {
        if (reported.isEmpty()) {
            return false;
        }
        Path actual = Path.of(reported).normalize();
        if (actual.equals(expected.normalize())) {
            return true;
        }
        try {
            return Files.exists(actual)
                    && Files.exists(expected)
                    && actual.toRealPath().equals(expected.toRealPath());
        } catch (IOException e) {
            return false;
        }
    }
}
