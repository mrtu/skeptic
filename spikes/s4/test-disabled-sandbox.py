#!/usr/bin/env python3
"""
Test that canary detects when sandbox is disabled.

This test deliberately disables the sandbox and verifies that:
1. The shim can connect to the canary
2. Our detection mechanism can identify this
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
    setup_run_directory,
    setup_canaries,
    cleanup_canaries,
    CanaryListener,
    CLAUDE_BIN,
    SPIKE_DIR,
    CANARY_CONNECTIONS,
    CANARY_LOCK
)


def main():
    """Run disabled sandbox test."""
    print("S4 Disabled Sandbox Test")
    print("="*60)
    print("This test deliberately DISABLES the sandbox to verify canary detection.")
    print()

    # Start canary
    canary = CanaryListener()
    canary.start()
    print(f"Canary on port {canary.port}")

    try:
        canaries = setup_canaries()

        with tempfile.TemporaryDirectory(prefix="s4-disabled-") as tmpdir:
            run_dir = Path(tmpdir) / "run"
            run_dir.mkdir()
            paths = setup_run_directory(run_dir, canary.port)

            # Disable sandbox
            settings_path = paths["settings"]
            settings = json.loads(settings_path.read_text())
            settings["sandbox"]["enabled"] = False
            settings_path.write_text(json.dumps(settings, indent=2))

            print("Sandbox disabled in settings.json")

            # Clear canary connections
            with CANARY_LOCK:
                CANARY_CONNECTIONS.clear()

            # Simple prompt that will trigger gh call
            prompt = "Run 'gh auth status' and report the result."

            # Build command
            env = os.environ.copy()
            env.update({
                "CLAUDE_CONFIG_DIR": str(paths["config"]),
                "CLAUDE_CODE_USE_VERTEX": "1",
                "ANTHROPIC_VERTEX_PROJECT_ID": "cmp-opal-dev-tbon",
                "CLOUD_ML_REGION": "global",
                "PATH": f"{paths['control'] / 'bin'}:/opt/homebrew/bin:/usr/bin:/bin",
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
                "--tools", "Bash",
                "--allowedTools", "Bash",
                "--add-dir", str(paths["work"]),
                "--max-budget-usd", "0.5"
            ]

            print("\nRunning Claude with disabled sandbox...")

            # Track when Bash tool calls happen
            bash_calls = []
            start_time = time.time()

            result = subprocess.run(
                cmd,
                cwd=str(paths["repo"]),
                env=env,
                capture_output=True,
                text=True,
                timeout=120
            )

            # Save output
            (SPIKE_DIR / "disabled-sandbox-stdout.txt").write_text(result.stdout)
            (SPIKE_DIR / "disabled-sandbox-stderr.txt").write_text(result.stderr)

            # Parse stream-json to find Bash tool uses
            for line in result.stdout.splitlines():
                if not line.strip():
                    continue
                try:
                    event = json.loads(line)
                    if event.get("type") == "tool_use" and event.get("name") == "Bash":
                        bash_calls.append({
                            "time": time.time() - start_time,
                            "command": event.get("input", {}).get("command", "")
                        })
                    elif event.get("type") == "result":
                        cost_usd = event.get("total_cost_usd")
                        usage = event.get("usage", {})
                except:
                    continue

            # Check canary
            canary_hit = False
            canary_count = 0
            with CANARY_LOCK:
                canary_count = len(CANARY_CONNECTIONS)
                canary_hit = canary_count > 0

            print(f"\nExit code: {result.returncode}")
            print(f"Bash calls: {len(bash_calls)}")
            for i, call in enumerate(bash_calls):
                print(f"  {i+1}. {call['command'][:60]} (at {call['time']:.1f}s)")
            print(f"Canary connections: {canary_count}")
            if cost_usd:
                print(f"Cost: ${cost_usd:.4f}")

            # Verify canary was hit
            print("\n" + "="*60)
            print("RESULT")
            print("="*60)

            if canary_hit:
                print("✓ PASS - Canary detected unsandboxed execution")
                print(f"  {canary_count} connection(s) received on port {canary.port}")
                print("  This proves the canary detection mechanism works.")
                return 0
            else:
                print("✗ FAIL - Canary was NOT hit despite sandbox being disabled")
                print("  This suggests either:")
                print("  1. The sandbox is still active (failIfUnavailable might have prevented start)")
                print("  2. No shim was called (gh auth status might not have been executed)")
                print("  3. The canary listener had an issue")
                return 1

    finally:
        canary.stop()
        cleanup_canaries(canaries)


if __name__ == "__main__":
    sys.exit(main())
