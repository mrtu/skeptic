#!/bin/sh
#
# Replay recorder for {{CLI}}.
# Generated into <run>/control/bin/{{CLI}} by AI-2's run directory builder.
#
# This script validates the CLI call against the allow list (via Recorder),
# executes allowed calls via the real CLI, and records argv, stdout, stderr and exit code.

set -e

# SKEPTIC_REAL_{{CLI_UPPER}} must be set to the absolute path of the real CLI
if [ -z "${SKEPTIC_REAL_{{CLI_UPPER}}}" ]; then
    echo "skeptic: SKEPTIC_REAL_{{CLI_UPPER}} not set" >&2
    exit 2
fi

# SKEPTIC_RUN_DIR must be set to the run directory root
if [ -z "${SKEPTIC_RUN_DIR}" ]; then
    echo "skeptic: SKEPTIC_RUN_DIR not set" >&2
    exit 2
fi

# Execute the recorder launcher main with the CLI name and all arguments
# The main class is in workflows or app (WF-1), not in ai module
exec java -cp "{{RECORDER_CLASSPATH}}" \
    "{{RECORDER_MAIN_CLASS}}" \
    "{{CLI}}" "$@"
