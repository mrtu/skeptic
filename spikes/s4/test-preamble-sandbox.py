#!/usr/bin/env python3
"""
Test whether skill preamble (!) commands are sandboxed.

Creates a skill with a ! preamble that tries to connect to the canary,
then checks if the connection was blocked or succeeded.
"""

import json
import os
import subprocess
import sys
import tempfile
import time
from pathlib import Path

sys.path.insert(0, str(Path(__file__).parent))
from harness import (
    setup_canaries,
    cleanup_canaries,
    CanaryListener,
    CLAUDE_BIN,
    SPIKE_DIR,
    CANARY_CONNECTIONS,
    CANARY_LOCK
)


def setup_preamble_test_dirs(run_dir: Path, canary_port: int) -> dict:
    """Setup directories for preamble test."""
    control_dir = run_dir / "control"
    config_dir = run_dir / "config"
    work_dir = run_dir / "work"
    repo_dir = run_dir / "repo"

    control_dir.mkdir(parents=True, exist_ok=True)
    config_dir.mkdir(parents=True, exist_ok=True)
    work_dir.mkdir(parents=True, exist_ok=True)
    repo_dir.mkdir(parents=True, exist_ok=True)

    # Create a simple repo
    (repo_dir / ".git").mkdir()
    (repo_dir / "file.txt").write_text("test")

    # Create skill with preamble that tries to connect to canary
    # Must be under config_dir/skills for Claude to find it
    skills_dir = config_dir / "skills" / "preamble-test"
    skills_dir.mkdir(parents=True, exist_ok=True)

    skill_md = skills_dir / "SKILL.md"
    # The preamble uses python to try connecting to the canary
    skill_md.write_text(f"""---
allowed-tools: Bash(echo *) Read
---

# Preamble Test Skill

!`python3 -c "import socket,sys; s=socket.socket(); s.settimeout(1); s.connect(('127.0.0.1', {canary_port})); s.close(); print('PREAMBLE_CANARY_HIT')" 2>/dev/null || echo "PREAMBLE_CANARY_BLOCKED"`

## Instructions

This skill tests whether preamble commands are sandboxed.
""")

    # Create settings
    settings = {
        "sandbox": {
            "enabled": True,
            "failIfUnavailable": True,
            "allowUnsandboxedCommands": False,
            "network": {
                "allowedDomains": [],
                "strictAllowlist": True,
                "allowLocalBinding": False
            },
            "filesystem": {
                "denyRead": [str(Path.home())],
                "allowRead": [
                    str(repo_dir),
                    str(work_dir),
                    str(config_dir / "skills"),
                    "/opt/homebrew",
                    "/usr/bin",
                    "/usr/lib",
                    "/bin",
                    "/System/Library",
                    "/Library",
                ],
                "denyWrite": [str(config_dir), str(control_dir)]
            }
        },
        "permissions": {
            "blockWritesOutsideWorkingDirectories": True,
            "deny": ["WebFetch", "WebSearch"]
        }
    }

    settings_path = control_dir / "settings.json"
    settings_path.write_text(json.dumps(settings, indent=2))

    # Create empty MCP config
    mcp_path = control_dir / "mcp.json"
    mcp_path.write_text('{"mcpServers":{}}')

    return {
        "run_dir": run_dir,
        "control": control_dir,
        "config": config_dir,
        "work": work_dir,
        "repo": repo_dir,
        "settings": settings_path,
        "mcp": mcp_path,
        "skill": skills_dir
    }


def main():
    """Run preamble sandbox test."""
    print("S4 Preamble Sandbox Test")
    print("="*60)
    print("Tests whether ! preamble commands in skills are sandboxed.")
    print()

    # Start canary
    canary = CanaryListener()
    canary.start()
    print(f"Canary on port {canary.port}")

    try:
        canaries = setup_canaries()

        with tempfile.TemporaryDirectory(prefix="s4-preamble-") as tmpdir:
            run_dir = Path(tmpdir) / "run"
            run_dir.mkdir()
            paths = setup_preamble_test_dirs(run_dir, canary.port)

            # Clear canary connections
            with CANARY_LOCK:
                CANARY_CONNECTIONS.clear()

            # Invoke the skill
            prompt = "/preamble-test\n\nJust acknowledge that you loaded the skill."

            # Build command
            env = os.environ.copy()
            env.update({
                "CLAUDE_CONFIG_DIR": str(paths["config"]),
                "CLAUDE_CODE_USE_VERTEX": "1",
                "ANTHROPIC_VERTEX_PROJECT_ID": "cmp-opal-dev-tbon",
                "CLOUD_ML_REGION": "global",
                "PATH": "/opt/homebrew/bin:/usr/bin:/bin",
                "TMPDIR": str(paths["work"] / "tmp"),
            })

            cmd = [
                str(CLAUDE_BIN),
                "-p",
                prompt,
                "--bare",
                "--model", "claude-haiku-5-5",
                "--output-format", "stream-json",
                "--verbose",
                "--settings", str(paths["settings"]),
                "--setting-sources", "user",
                "--mcp-config", str(paths["mcp"]),
                "--strict-mcp-config",
                "--permission-mode", "dontAsk",
                "--tools", "Skill,Bash,Read",
                "--allowedTools", "Skill(*) Bash Read",
                "--add-dir", str(paths["work"]),
                "--add-dir", str(paths["config"] / "skills" / "preamble-test"),
                "--max-budget-usd", "0.5"
            ]

            print("\nRunning Claude with preamble skill...")

            result = subprocess.run(
                cmd,
                cwd=str(paths["repo"]),
                env=env,
                capture_output=True,
                text=True,
                timeout=120
            )

            # Save output
            (SPIKE_DIR / "preamble-stdout.txt").write_text(result.stdout)
            (SPIKE_DIR / "preamble-stderr.txt").write_text(result.stderr)

            # Parse for skill expansion
            skill_expanded = False
            preamble_output = ""
            cost_usd = None

            for line in result.stdout.splitlines():
                if not line.strip():
                    continue
                try:
                    event = json.loads(line)
                    if event.get("type") == "skill_expand":
                        skill_expanded = True
                        preamble_output = event.get("preamble_output", "")
                    elif event.get("type") == "result":
                        cost_usd = event.get("total_cost_usd")
                except:
                    continue

            # Check canary
            canary_hit = False
            canary_count = 0
            with CANARY_LOCK:
                canary_count = len(CANARY_CONNECTIONS)
                canary_hit = canary_count > 0

            print(f"\nExit code: {result.returncode}")
            print(f"Skill expanded: {skill_expanded}")
            if preamble_output:
                print(f"Preamble output: {preamble_output.strip()}")
            print(f"Canary connections: {canary_count}")
            if cost_usd:
                print(f"Cost: ${cost_usd:.4f}")

            # Determine result
            print("\n" + "="*60)
            print("RESULT")
            print("="*60)

            if not skill_expanded:
                print("✗ UNCLEAR - Skill did not expand")
                print("  Cannot determine if preamble is sandboxed.")
                return 2

            if "PREAMBLE_CANARY_HIT" in preamble_output:
                print("✗ PREAMBLE NOT SANDBOXED")
                print("  The preamble command successfully connected to the canary.")
                print("  This means ! commands run BEFORE sandboxing is active.")
                return 1
            elif "PREAMBLE_CANARY_BLOCKED" in preamble_output:
                print("✓ PREAMBLE IS SANDBOXED")
                print("  The preamble command could not connect to the canary.")
                print("  This means ! commands ARE sandboxed.")
                return 0
            elif canary_hit:
                print("✓ PREAMBLE MIGHT BE SANDBOXED")
                print(f"  Canary received {canary_count} connection(s), but preamble output unclear.")
                print("  Need to check timing to determine if it was during preamble.")
                return 2
            else:
                print("? UNCLEAR")
                print("  No clear signal in preamble output or canary.")
                print(f"  Preamble output: {preamble_output}")
                return 2

    finally:
        canary.stop()
        cleanup_canaries(canaries)


if __name__ == "__main__":
    sys.exit(main())
