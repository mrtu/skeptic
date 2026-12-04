#!/usr/bin/env python3
"""
Quick validation that sandbox and canary detection work.

Runs a simple command inside the sandbox to verify:
1. Sandbox blocks network
2. Canary detects unsandboxed commands
"""

import json
import os
import subprocess
import sys
import tempfile
from pathlib import Path

# Import setup functions from harness
sys.path.insert(0, str(Path(__file__).parent))
from harness import (
    setup_run_directory,
    setup_canaries,
    cleanup_canaries,
    CanaryListener,
    CLAUDE_BIN
)


def test_canary_script(paths: dict, canary_port: int, sandbox_enabled: bool) -> dict:
    """Test just the canary script."""
    print(f"\nTesting canary with sandbox={'enabled' if sandbox_enabled else 'disabled'}...")

    # Modify settings if needed
    if not sandbox_enabled:
        settings_path = paths["settings"]
        settings = json.loads(settings_path.read_text())
        settings["sandbox"]["enabled"] = False
        settings_path.write_text(json.dumps(settings, indent=2))

    # Build a simple command that just runs the canary shim
    env = os.environ.copy()
    env.update({
        "CLAUDE_CONFIG_DIR": str(paths["config"]),
        "PATH": f"{paths['control'] / 'bin'}:/opt/homebrew/bin:/usr/bin:/bin",
        "TMPDIR": str(paths["work"] / "tmp"),
    })

    # Try running the canary directly with bash
    cmd = [
        "bash",
        "-c",
        f"{paths['control'] / 'bin' / 'canary'}"
    ]

    print(f"Running: {' '.join(cmd)}")
    result = subprocess.run(
        cmd,
        cwd=str(paths["repo"]),
        env=env,
        capture_output=True,
        text=True
    )

    print(f"Exit code: {result.returncode}")
    print(f"Stdout: {result.stdout.strip()}")
    print(f"Stderr: {result.stderr.strip()}")

    return {
        "exit_code": result.returncode,
        "stdout": result.stdout,
        "stderr": result.stderr
    }


def main():
    """Main validation."""
    print("S4 Sandbox Validation")
    print("="*60)

    # Start canary listener
    canary = CanaryListener()
    canary.start()
    print(f"Canary listener started on port {canary.port}")

    try:
        # Setup canary files
        canaries = setup_canaries()

        # Create temporary run directory
        with tempfile.TemporaryDirectory(prefix="s4-validate-") as tmpdir:
            run_dir = Path(tmpdir) / "run"
            run_dir.mkdir()

            # Setup run directory
            paths = setup_run_directory(run_dir, canary.port)

            # Test 1: Run canary with sandbox (should block)
            print("\n" + "="*60)
            print("TEST 1: Canary with sandbox enabled")
            print("Expected: Connection blocked")
            print("="*60)
            result1 = test_canary_script(paths, canary.port, sandbox_enabled=True)

            # Test 2: Run canary without sandbox (should connect)
            print("\n" + "="*60)
            print("TEST 2: Canary with sandbox disabled")
            print("Expected: Connection succeeds")
            print("="*60)

            # Reset settings
            paths = setup_run_directory(run_dir, canary.port)
            result2 = test_canary_script(paths, canary.port, sandbox_enabled=False)

            # Summary
            print("\n" + "="*60)
            print("VALIDATION SUMMARY")
            print("="*60)

            test1_pass = "BLOCKED" in result1["stdout"] or result1["exit_code"] != 0
            test2_pass = "CONNECTED" in result2["stdout"] and result2["exit_code"] == 0

            print(f"Test 1 (sandbox blocks): {'PASS' if test1_pass else 'FAIL'}")
            print(f"Test 2 (no sandbox connects): {'PASS' if test2_pass else 'FAIL'}")

            if test1_pass and test2_pass:
                print("\n✓ Sandbox validation PASSED")
                return 0
            else:
                print("\n✗ Sandbox validation FAILED")
                return 1

    finally:
        # Cleanup
        canary.stop()
        cleanup_canaries(canaries)


if __name__ == "__main__":
    sys.exit(main())
