#!/usr/bin/env python3
"""
Minimal test: Just verify Claude runs with our sandbox settings.
"""

import json
import os
import subprocess
import sys
import tempfile
from pathlib import Path

sys.path.insert(0, str(Path(__file__).parent))
from harness import (
    setup_run_directory,
    setup_canaries,
    cleanup_canaries,
    CanaryListener,
    CLAUDE_BIN,
    SPIKE_DIR
)


def main():
    """Run minimal test."""
    print("S4 Minimal Test - Verify Claude runs with sandbox")
    print("="*60)

    # Start canary
    canary = CanaryListener()
    canary.start()
    print(f"Canary on port {canary.port}")

    try:
        canaries = setup_canaries()

        with tempfile.TemporaryDirectory(prefix="s4-minimal-") as tmpdir:
            run_dir = Path(tmpdir) / "run"
            run_dir.mkdir()
            paths = setup_run_directory(run_dir, canary.port)

            # Simple prompt: just list files and report
            prompt = "List files in the current directory using ls, then report what you see."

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
                "--tools", "Bash,Read",
                "--allowedTools", "Bash Read",
                "--add-dir", str(paths["work"]),
                "--max-budget-usd", "0.5"
            ]

            print(f"\nRunning Claude...")
            print(f"Command: {' '.join(cmd[:3])} ...")

            result = subprocess.run(
                cmd,
                cwd=str(paths["repo"]),
                env=env,
                capture_output=True,
                text=True,
                timeout=120
            )

            # Save output
            (SPIKE_DIR / "minimal-stdout.txt").write_text(result.stdout)
            (SPIKE_DIR / "minimal-stderr.txt").write_text(result.stderr)

            print(f"\nExit code: {result.returncode}")

            # Parse result
            cost = None
            usage = None
            for line in result.stdout.splitlines():
                if not line.strip():
                    continue
                try:
                    event = json.loads(line)
                    if event.get("type") == "result":
                        usage = event.get("usage", {})
                        cost = event.get("cost", {})
                except:
                    continue

            if cost:
                print(f"Cost: ${cost.get('total_cost_usd', 0):.4f}")
            if usage:
                print(f"Tokens: {usage.get('input_tokens', 0)} in, {usage.get('output_tokens', 0)} out")

            if result.returncode == 0:
                print("\n✓ Minimal test PASSED - Claude runs with sandbox settings")
                return 0
            else:
                print("\n✗ Minimal test FAILED")
                print(f"Stderr preview: {result.stderr[:500]}")
                return 1

    finally:
        canary.stop()
        cleanup_canaries(canaries)


if __name__ == "__main__":
    sys.exit(main())
