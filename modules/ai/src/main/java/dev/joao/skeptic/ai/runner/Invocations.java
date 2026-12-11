package dev.joao.skeptic.ai.runner;

import dev.joao.skeptic.ai.rundir.AskDirectory;
import dev.joao.skeptic.ai.rundir.ContextWorkspace;
import dev.joao.skeptic.ai.rundir.ExplainDirectory;
import dev.joao.skeptic.ai.rundir.RunDirectory;
import dev.joao.skeptic.core.model.PrNumber;
import java.math.BigDecimal;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * Builds the argv and environment of DESIGN §7.3. Pure: no files are read or written.
 *
 * <p>Path-scoped permission rules use the documented absolute form {@code //path}: a rule for
 * {@code /Users/x/run/repo} is {@code Read(//Users/x/run/repo/**)}.
 */
public final class Invocations {
    /** The skill the review prompt calls, and the name of its copy under {@code config/skills}. */
    public static final String SKILL = "code-review";

    /** The permission mode every run uses. */
    public static final String PERMISSION_MODE = "dontAsk";

    /**
     * The built-in tools of {@code --tools} (DESIGN §7.3). {@code system/init} must list exactly these, plus the
     * {@code skeptic} server's tools.
     */
    public static final List<String> TOOLS = List.of("Bash", "Read", "Grep", "Glob", "Edit", "Write", "Skill");

    private static final Pattern TOKEN = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._:@\\-]*");

    private Invocations() {}

    /** The run root: the parent of {@code repo/}, {@code work/}, {@code config/} and {@code control/}. */
    public static Path runRoot(RunDirectory directory) {
        Path parent = directory.repo().getParent();
        if (parent == null) {
            throw new IllegalArgumentException("repo has no parent: " + directory.repo());
        }
        return parent;
    }

    /** The prompt of a review: {@code /code-review <N>}. */
    public static String reviewPrompt(PrNumber pr) {
        return "/" + SKILL + " " + pr.value();
    }

    /** A first review of {@code pr} (§7.3). */
    public static Invocation review(
            ClaudeSettings settings,
            RunDirectory directory,
            PrNumber pr,
            String model,
            String effort,
            BigDecimal budgetUsd,
            int canaryPort) {
        return build(settings, directory, reviewPrompt(pr), Optional.empty(), model, effort, budgetUsd, canaryPort);
    }

    /**
     * Any run in a run directory, with the flags of §7.3.
     *
     * @param resumeSession when present, {@code --resume <id>} follows the prompt and every other flag stays
     */
    public static Invocation build(
            ClaudeSettings settings,
            RunDirectory directory,
            String prompt,
            Optional<String> resumeSession,
            String model,
            String effort,
            BigDecimal budgetUsd,
            int canaryPort) {
        requireToken("model", model);
        requireToken("effort", effort);
        resumeSession.ifPresent(s -> requireToken("resume session", s));
        if (prompt.isBlank() || prompt.startsWith("-")) {
            throw new IllegalArgumentException("prompt must not be blank or start with '-'");
        }
        if (budgetUsd.signum() <= 0) {
            throw new IllegalArgumentException("budget must be positive: " + budgetUsd);
        }
        if (canaryPort < 1 || canaryPort > 65535) {
            throw new IllegalArgumentException("canary port out of range: " + canaryPort);
        }

        Path run = runRoot(directory);
        Path repo = directory.repo();
        Path work = directory.work();
        Path skills = directory.config().resolve("skills");
        Path skillCopy = skills.resolve(SKILL);
        Path bin = directory.control().resolve("bin");

        List<String> argv = new ArrayList<>();
        argv.add(settings.claudeExecutable().toString());
        argv.add("-p");
        argv.add(prompt);
        resumeSession.ifPresent(session -> {
            argv.add("--resume");
            argv.add(session);
        });
        argv.addAll(List.of("--model", model, "--effort", effort));
        argv.addAll(List.of("--output-format", "stream-json", "--verbose"));
        argv.addAll(List.of("--settings", directory.settingsFile().toString(), "--setting-sources", "user"));
        argv.addAll(List.of("--mcp-config", directory.mcpConfigFile().toString(), "--strict-mcp-config"));
        argv.addAll(List.of("--permission-mode", PERMISSION_MODE));
        argv.addAll(List.of("--tools", String.join(",", TOOLS)));
        argv.add("--allowedTools");
        argv.add("Bash");
        argv.add(rule("Read", repo));
        argv.add(rule("Read", work));
        argv.add(rule("Read", skills));
        argv.add(rule("Glob", repo));
        argv.add(rule("Glob", work));
        argv.add(rule("Grep", repo));
        argv.add(rule("Grep", work));
        argv.add(rule("Edit", work));
        argv.add("Skill(" + SKILL + ")");
        argv.add("mcp__skeptic");
        argv.addAll(List.of("--add-dir", work.toString(), "--add-dir", skillCopy.toString()));
        argv.addAll(
                List.of("--append-system-prompt-file", directory.addendumFile().toString()));
        argv.addAll(List.of("--max-budget-usd", budgetUsd.stripTrailingZeros().toPlainString()));

        Map<String, String> env = new LinkedHashMap<>(settings.extraEnvironment());
        env.put("CLAUDE_CONFIG_DIR", directory.config().toString());
        env.put("CLAUDE_CODE_USE_VERTEX", "1");
        env.put("ANTHROPIC_VERTEX_PROJECT_ID", settings.vertexProject());
        env.put("CLOUD_ML_REGION", settings.vertexRegion());
        env.put("CLAUDE_CODE_DISABLE_CLAUDE_MDS", "1");
        env.put("PATH", bin + ":/opt/homebrew/bin:/usr/bin:/bin");
        env.put("REVIEWS_DIR", directory.reviewsDir().toString());
        env.put("TMPDIR", work.resolve("tmp").toString());
        env.put("GIT_CONFIG_GLOBAL", "/dev/null");
        env.put("HOME", settings.home().toString());
        env.put("SKEPTIC_CANARY_PORT", Integer.toString(canaryPort));

        for (String arg : argv) {
            if (arg.startsWith("~") || arg.contains("(~")) {
                throw new IllegalStateException("argv must not use ~: " + arg);
            }
        }
        if (!run.isAbsolute()) {
            throw new IllegalStateException("run root must be absolute: " + run);
        }
        return new Invocation(argv, repo, env);
    }

    /** The built-in tools of an ask (THR §2.2): read-only, in {@code work/} only. No Bash, no write, no skill. */
    public static final List<String> ASK_TOOLS = List.of("Read", "Grep", "Glob");

    /** The fixed prompt of an ask (THR §2.2). Every variable text is in {@code context/}, which the addendum calls data. */
    public static final String ASK_PROMPT =
            "Answer the user's latest message in `context/thread.md` about the finding in `context/finding.md`";

    /**
     * An agent's turn on one finding (THR §2.2): {@link #ASK_PROMPT}, {@code --tools Read,Grep,Glob}, each allowed on
     * {@code //<run>/work/**} only, the {@code skeptic} MCP server, {@code --add-dir <run>/work} and nothing else,
     * working directory {@code <run>/work}. No shims on {@code PATH}, no {@code REVIEWS_DIR}, no {@code TMPDIR} in
     * the run. Always a fresh session: an ask never resumes.
     */
    public static Invocation ask(
            ClaudeSettings settings,
            AskDirectory directory,
            String model,
            String effort,
            BigDecimal budgetUsd,
            int canaryPort) {
        return context(settings, directory, ASK_PROMPT, model, effort, budgetUsd, canaryPort);
    }

    /**
     * The fixed prompt of an explanation (AI-9). Every variable text is in {@code context/}, which the addendum calls
     * data.
     */
    public static final String EXPLAIN_PROMPT =
            "Explain the impacted flows in `context/stories.md` with `submit_explanation`";

    /**
     * An explanation of a PR's impacted flows (AI-9): {@link #EXPLAIN_PROMPT} in exactly an ask's envelope, {@code
     * --tools Read,Grep,Glob} each allowed on the run's {@code work/} only, the {@code skeptic} MCP server and {@code
     * --add-dir} of {@code work/} alone. Always a fresh session.
     */
    public static Invocation explain(
            ClaudeSettings settings,
            ExplainDirectory directory,
            String model,
            String effort,
            BigDecimal budgetUsd,
            int canaryPort) {
        return context(settings, directory, EXPLAIN_PROMPT, model, effort, budgetUsd, canaryPort);
    }

    /** The fixed prompt of a read-only context run's kind. */
    public static String prompt(ContextWorkspace directory) {
        return switch (directory) {
            case AskDirectory ask -> ASK_PROMPT;
            case ExplainDirectory explain -> EXPLAIN_PROMPT;
        };
    }

    /** A read-only context run: the envelope every kind shares, with the kind's fixed prompt. */
    private static Invocation context(
            ClaudeSettings settings,
            ContextWorkspace directory,
            String prompt,
            String model,
            String effort,
            BigDecimal budgetUsd,
            int canaryPort) {
        requireToken("model", model);
        requireToken("effort", effort);
        if (budgetUsd.signum() <= 0) {
            throw new IllegalArgumentException("budget must be positive: " + budgetUsd);
        }
        if (canaryPort < 1 || canaryPort > 65535) {
            throw new IllegalArgumentException("canary port out of range: " + canaryPort);
        }
        Path work = directory.work();

        List<String> argv = new ArrayList<>();
        argv.add(settings.claudeExecutable().toString());
        argv.add("-p");
        argv.add(prompt);
        argv.addAll(List.of("--model", model, "--effort", effort));
        argv.addAll(List.of("--output-format", "stream-json", "--verbose"));
        argv.addAll(List.of("--settings", directory.settingsFile().toString(), "--setting-sources", "user"));
        argv.addAll(List.of("--mcp-config", directory.mcpConfigFile().toString(), "--strict-mcp-config"));
        argv.addAll(List.of("--permission-mode", PERMISSION_MODE));
        argv.addAll(List.of("--tools", String.join(",", ASK_TOOLS)));
        argv.add("--allowedTools");
        argv.add(rule("Read", work));
        argv.add(rule("Glob", work));
        argv.add(rule("Grep", work));
        argv.add("mcp__skeptic");
        argv.addAll(List.of("--add-dir", work.toString()));
        argv.addAll(
                List.of("--append-system-prompt-file", directory.addendumFile().toString()));
        argv.addAll(List.of("--max-budget-usd", budgetUsd.stripTrailingZeros().toPlainString()));

        Map<String, String> env = new LinkedHashMap<>(settings.extraEnvironment());
        env.put("CLAUDE_CONFIG_DIR", directory.config().toString());
        env.put("CLAUDE_CODE_USE_VERTEX", "1");
        env.put("ANTHROPIC_VERTEX_PROJECT_ID", settings.vertexProject());
        env.put("CLOUD_ML_REGION", settings.vertexRegion());
        env.put("CLAUDE_CODE_DISABLE_CLAUDE_MDS", "1");
        // As a review's without the shims: claude's own Grep may look for rg there
        env.put("PATH", "/opt/homebrew/bin:/usr/bin:/bin");
        env.put("GIT_CONFIG_GLOBAL", "/dev/null");
        env.put("HOME", settings.home().toString());
        env.put("SKEPTIC_CANARY_PORT", Integer.toString(canaryPort));

        for (String arg : argv) {
            if (arg.startsWith("~") || arg.contains("(~")) {
                throw new IllegalStateException("argv must not use ~: " + arg);
            }
        }
        return new Invocation(argv, work, env);
    }

    /** {@code Tool(//abs/path/**)}: the documented form of an absolute path in a permission rule. */
    static String rule(String tool, Path absolute) {
        String path = absolute.toString();
        if (!path.startsWith("/")) {
            throw new IllegalArgumentException("path must be absolute: " + path);
        }
        return tool + "(/" + path + "/**)";
    }

    private static void requireToken(String what, String value) {
        if (!TOKEN.matcher(value).matches()) {
            throw new IllegalArgumentException(what + " is not a plain token: " + value);
        }
    }
}
