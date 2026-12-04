#!/usr/bin/env python3
"""
Investigate --bare blocker for skill loading.

Tests what loads with:
- CLAUDE_CONFIG_DIR=<run>/config
- --setting-sources user
- cwd = repo with .claude/, CLAUDE.md, .mcp.json
- Various combinations of --bare and other flags
"""

import json
import os
import subprocess
import sys
import tempfile
from pathlib import Path

sys.path.insert(0, str(Path(__file__).parent))
from harness import CLAUDE_BIN, SPIKE_DIR


def setup_test_repo(repo_dir: Path, config_dir: Path) -> dict:
    """
    Setup a test repo with planted .claude/ content.
    Also setup a private CLAUDE_CONFIG_DIR.
    """

    # Initialize git repo
    repo_dir.mkdir(parents=True, exist_ok=True)
    (repo_dir / ".git").mkdir(exist_ok=True)

    # Plant project CLAUDE.md
    (repo_dir / "CLAUDE.md").write_text("""# Project CLAUDE.md

This is PROJECT context that should NOT load under --bare.
""")

    # Plant project .claude/settings.json
    repo_claude_dir = repo_dir / ".claude"
    repo_claude_dir.mkdir()
    (repo_claude_dir / "settings.json").write_text('{"project_setting": "SHOULD_NOT_LOAD"}')

    # Plant project .claude/skills/
    repo_skills_dir = repo_claude_dir / "skills" / "project-skill"
    repo_skills_dir.mkdir(parents=True)
    (repo_skills_dir / "SKILL.md").write_text("""---
allowed-tools: Bash
---

# Project Skill

This is a PROJECT skill that should NOT load under --bare.
""")

    # Plant project .mcp.json
    (repo_dir / ".mcp.json").write_text('{"mcpServers": {"project-mcp": {"command": "echo"}}}')

    # Setup private CLAUDE_CONFIG_DIR with our target skill
    config_skills_dir = config_dir / "skills" / "target-skill"
    config_skills_dir.mkdir(parents=True, exist_ok=True)
    (config_skills_dir / "SKILL.md").write_text("""---
allowed-tools: Bash(echo *)
---

# Target Skill

This is the skill we WANT to load.

!`echo "TARGET_SKILL_PREAMBLE_RAN"`

## Instructions

This skill should load in the right configuration.
""")

    return {
        "repo_dir": repo_dir,
        "config_dir": config_dir,
        "config_skills_dir": config_skills_dir
    }


def test_configuration(config_name: str, paths: dict, **kwargs) -> dict:
    """Test a specific configuration and check what loads."""

    print(f"\n{'='*70}")
    print(f"Config: {config_name}")
    print(f"Flags: {kwargs}")
    print(f"{'='*70}")

    env = os.environ.copy()
    env.update({
        "CLAUDE_CONFIG_DIR": str(paths["config_dir"]),
        "CLAUDE_CODE_USE_VERTEX": "1",
        "ANTHROPIC_VERTEX_PROJECT_ID": "cmp-opal-dev-tbon",
        "CLOUD_ML_REGION": "global",
    })

    # Base command
    cmd = [
        str(CLAUDE_BIN),
        "-p", "/target-skill\n\nAcknowledge loading.",
        "--model", "claude-haiku-5-5",
        "--output-format", "stream-json",
        "--verbose",
        "--setting-sources", "user",
        "--permission-mode", "dontAsk",
        "--max-budget-usd", "0.5"
    ]

    # Add optional flags
    if kwargs.get("bare"):
        cmd.insert(3, "--bare")
    if kwargs.get("disable_slash_commands"):
        cmd.append("--disable-slash-commands")
    if kwargs.get("tools"):
        cmd.extend(["--tools", kwargs["tools"]])
    if kwargs.get("allowed_tools"):
        cmd.extend(["--allowedTools", kwargs["allowed_tools"]])
    if kwargs.get("add_dir"):
        for d in kwargs["add_dir"]:
            cmd.extend(["--add-dir", d])
    if kwargs.get("plugin_dir"):
        cmd.extend(["--plugin-dir", kwargs["plugin_dir"]])

    result = subprocess.run(
        cmd,
        cwd=str(paths["repo_dir"]),
        env=env,
        capture_output=True,
        text=True,
        timeout=120
    )

    # Save output
    (SPIKE_DIR / f"bare-{config_name}-stdout.txt").write_text(result.stdout)
    (SPIKE_DIR / f"bare-{config_name}-stderr.txt").write_text(result.stderr)

    # Parse init event and results
    init_event = None
    cost_usd = None
    response_text = ""
    skill_expanded = False

    for line in result.stdout.splitlines():
        if not line.strip():
            continue
        try:
            event = json.loads(line)
            event_type = event.get("type")

            if event_type == "system" and event.get("subtype") == "init":
                init_event = event
            elif event_type == "result":
                cost_usd = event.get("total_cost_usd")
                response_text = event.get("result", "")
                if "TARGET_SKILL_PREAMBLE_RAN" in response_text or "Target Skill" in response_text:
                    skill_expanded = True
        except:
            continue

    # Analyze init event
    findings = {}
    if init_event:
        findings["slash_commands"] = init_event.get("slash_commands", [])
        findings["skills"] = init_event.get("skills", [])
        findings["mcp_servers"] = init_event.get("mcp_servers", [])
        findings["tools"] = init_event.get("tools", [])

        # Check for leaks
        findings["project_skill_loaded"] = "project-skill" in findings["slash_commands"]
        findings["project_mcp_loaded"] = any("project-mcp" in str(s) for s in findings["mcp_servers"])
        findings["target_skill_loaded"] = "target-skill" in findings["slash_commands"]

    print(f"\nInit event analysis:")
    if init_event:
        print(f"  Skills: {findings['skills'][:5]}")  # First 5
        print(f"  Slash commands count: {len(findings['slash_commands'])}")
        print(f"  Project skill loaded: {findings.get('project_skill_loaded', 'N/A')}")
        print(f"  Project MCP loaded: {findings.get('project_mcp_loaded', 'N/A')}")
        print(f"  Target skill loaded: {findings.get('target_skill_loaded', 'N/A')}")
        print(f"  Tools: {findings['tools']}")
    else:
        print("  NO INIT EVENT")

    print(f"\nSkill expansion:")
    print(f"  Target skill expanded: {skill_expanded}")
    if cost_usd:
        print(f"  Cost: ${cost_usd:.4f}")

    return {
        "config_name": config_name,
        "init_event": init_event is not None,
        "findings": findings if init_event else {},
        "skill_expanded": skill_expanded,
        "cost_usd": cost_usd,
        "response_preview": response_text[:200]
    }


def main():
    """Run bare blocker tests."""
    print("S4 Bare Blocker Investigation")
    print("="*70)

    with tempfile.TemporaryDirectory(prefix="s4-bare-") as tmpdir:
        repo_dir = Path(tmpdir) / "repo"
        config_dir = Path(tmpdir) / "config"

        paths = setup_test_repo(repo_dir, config_dir)

        results = []

        # Config 1: With --bare (baseline)
        result_1 = test_configuration(
            "1-bare-baseline",
            paths,
            bare=True,
            tools="Skill,Bash",
            allowed_tools="Skill(*) Bash"
        )
        results.append(result_1)

        # Config 2: Without --bare (compare)
        result_2 = test_configuration(
            "2-no-bare",
            paths,
            bare=False,
            tools="Skill,Bash",
            allowed_tools="Skill(*) Bash"
        )
        results.append(result_2)

        # Config 3: Bare + add-dir for skills
        result_3 = test_configuration(
            "3-bare-add-dir-skills",
            paths,
            bare=True,
            tools="Skill,Bash",
            allowed_tools="Skill(*) Bash",
            add_dir=[str(paths["config_skills_dir"])]
        )
        results.append(result_3)

        # Config 4: Bare + plugin-dir
        result_4 = test_configuration(
            "4-bare-plugin-dir",
            paths,
            bare=True,
            tools="Skill,Bash",
            allowed_tools="Skill(*) Bash",
            plugin_dir=str(paths["config_skills_dir"])
        )
        results.append(result_4)

        # Config 5: No bare + disable-slash-commands
        result_5 = test_configuration(
            "5-no-bare-disable-slash",
            paths,
            bare=False,
            tools="Skill,Bash",
            allowed_tools="Skill(*) Bash",
            disable_slash_commands=True
        )
        results.append(result_5)

        # Summary
        print("\n\n" + "="*70)
        print("BARE BLOCKER SUMMARY")
        print("="*70)

        total_cost = sum(r['cost_usd'] for r in results if r['cost_usd'])

        for r in results:
            print(f"\n{r['config_name']}:")
            print(f"  Target skill loaded: {r['skill_expanded']}")
            print(f"  Project skill leaked: {r['findings'].get('project_skill_loaded', 'N/A')}")
            cost = f"${r['cost_usd']:.4f}" if r['cost_usd'] else "N/A"
            print(f"  Cost: {cost}")

        print(f"\nTotal cost: ${total_cost:.4f}")

        # Save results
        results_file = SPIKE_DIR / "bare-blocker-results.json"
        results_file.write_text(json.dumps(results, indent=2))

        # Recommendation
        working = [r for r in results if r['skill_expanded'] and not r['findings'].get('project_skill_loaded', True)]
        if working:
            print("\n✓ Found working configuration:")
            for r in working:
                print(f"  {r['config_name']}")
            return 0
        else:
            print("\n✗ No configuration loads target skill without project leak")
            return 1


if __name__ == "__main__":
    sys.exit(main())
