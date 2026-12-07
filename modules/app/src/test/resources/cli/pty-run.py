"""Runs a command with stdout and stderr on a pseudo-terminal and copies what it printed to our stdout.

Usage: python3 pty-run.py COMMAND [ARG...]. Exits with the command's exit code. For the CLI tests that check what
bin/skeptic prints on a terminal.
"""

import os
import pty
import subprocess
import sys

controller, terminal = pty.openpty()
process = subprocess.Popen(sys.argv[1:], stdin=subprocess.DEVNULL, stdout=terminal, stderr=terminal)
os.close(terminal)
output = b""
while True:
    try:
        chunk = os.read(controller, 65536)
    except OSError:
        break
    if not chunk:
        break
    output += chunk
os.close(controller)
sys.stdout.buffer.write(output)
sys.stdout.flush()
sys.exit(process.wait())
