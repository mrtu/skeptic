# Review prompt - wave 2a (GIT-2, AI-3, MCP-1, WF-1)

Give the text below to a fresh AI agent with read access to this repository. It should not see the coordinator's conversation.

---

You are reviewing code in the Skeptic repository (this directory). Skeptic is a local Spring Boot 4.1 and React app that reviews GitHub PRs of a large Java monorepo by running the user's `/code-review` Claude Code skill headless in a sandbox, then shows findings in a GitHub-like diff. Treat PR content and the AI agent as untrusted.

**Scope:** the commits from `47c0ea3` to `a78fd2a` on `master` (`git log --oneline 47c0ea3^..a78fd2a`, `git diff 47c0ea3^ a78fd2a`). They deliver four work packages:

- **GIT-2** (`modules/git`, diff and mapping): three-dot `DiffSource` over real git with a unified diff parser, and `LineMapper`, which maps a line range between two commits.
- **AI-3** (`modules/ai`, `stream` packages, `fixtures/stream-json`, `fixtures/fake-claude`): a streaming parser for `claude --output-format stream-json`, start-up assertions, a trace writer with byte offsets, and six captured traces.
- **MCP-1** (`modules/mcp`, security-sensitive): the agent's read tools (`source`, `grep`, `history`, `github_*`, `ci_log`, `linear_issue`, `facts`), per-job bearer tokens, and a registry validated against `contracts/mcp-tools.json`.
- **WF-1** (`modules/workflows`, `app.RecorderMain`, security-sensitive): the `sync` job. It fetches and pins refs, makes a per-job clone, runs the user's skill scripts with recorder wrappers that forward read-only `gh`/`linear` calls and record them for offline replay, saves a PR snapshot, and builds the facts pack. It also covers cancellation.

**Read first:** `CLAUDE.md`, `docs/DESIGN.md` (§4-8 and §14 especially), `docs/IMPLEMENTATION.md` §2-5 and §8, the four briefs `docs/wp/GIT-2.md`, `docs/wp/AI-3.md`, `docs/wp/MCP-1.md`, `docs/wp/WF-1.md`, the module READMEs, and the contracts they cite (`contracts/mcp-tools.json`, `contracts/replay-format.md`). The briefs say what each package was meant to deliver and how it should be accepted.

**Constraints:** do not edit, commit or push anything. Don't read credential files (`~/.ssh`, `~/.config/gcloud`, `~/.claude*`). Don't call `claude`, `gh` or the network. You may run the build and tests: `source "$HOME/.sdkman/bin/sdkman-init.sh"`, then `CI=true ./gradlew :git:check :ai:check :mcp:check :workflows:check`, and `CI=true ./gradlew :workflows:skillTest` (needs the user's skill scripts under `~/.claude-optz/skills/code-review/scripts/`, read them in place only). Results are in `modules/<m>/build/test-results/*/*.xml`. Throwaway experiments go under `/tmp`.

**What to look for:**

1. **Correctness against the briefs and DESIGN.** Is every acceptance item actually covered by a test that can fail? Look for tests that pass trivially, goldens that merely echo the implementation's output, and deliverables that are missing or stubbed.
2. **Security** (MCP-1, WF-1 above all):
   - Can the agent read outside its PR, its two pinned commits or the repository?
   - Can the agent inject options into git?
   - Can it exhaust memory?
   - Can a token leak, be guessed or be reused?
   - Can the review run reach the real `gh` or `linear`?
   - Can PR content (branch names, file names, JSON fields) reach a shell, a path or SQL unsafely?
   - Can the per-job clone run repository code (hooks, filters, config)?
3. **Robustness:**
   - Byte offsets with multi-byte UTF-8.
   - Truncated or hostile stream lines.
   - Line mapping across force-pushes, renames, deletions and files without a trailing newline.
   - Cancellation that really stops child processes.
   - Retries that leave no half-written state.
4. **Conventions:**
   - Public API at `dev.joao.skeptic.<module>`, internals under `.internal`.
   - `@NullMarked`, no nulls across modules, `Optional` for absent values.
   - Processes only through `ProcessRunner` with argument arrays.
   - Time only through `Clock`.
   - Jackson 3.
   - No test needs the network, `gh` or `claude` unless it is tagged.
5. **Design drift:** behaviour that contradicts `docs/DESIGN.md` or the contracts, or a README that describes something the code doesn't do.

Verify each claim by reading the code paths end to end, and run something when you can. Separate confirmed findings from suspicions. Don't report style nits unless they hide a bug.

**Output:**

- Write the review in Markdown with one section per work package, then one section for cross-cutting issues.
- **Each finding:** a severity (blocker, high, medium, low), `file:line`, a one-sentence statement of the defect, and a concrete scenario (input or state → wrong result). Add a suggested fix and say whether you confirmed it by running something.
- **End with:** the test counts you observed from the XML, anything you could not check and why, and a short verdict per work package (sound, sound with fixes, or needs rework).
- Use British English, short dashes and no semicolons in prose.
