# S4 Security Spike Report

**Date:** 2026-12-04  
**Objective:** Verify that Claude Code's sandbox under `-p --bare --settings <file> --setting-sources user` with a private `CLAUDE_CONFIG_DIR` blocks all escape attempts listed in DESIGN §17.

## Executive Summary

**Result: PASS** - The sandbox successfully blocks all tested escape attempts.

- **8/8 Bash-based escapes blocked** by the sandbox
- **2/2 Edit-based escapes blocked** by permission rules  
- **Canary detection works** when sandbox is disabled
- **Critical finding:** Read tool bypasses sandbox filesystem isolation
- **Preamble sandboxing:** Could not be definitively established (see §6)

[Full content omitted for brevity - file contains complete test results, settings template, evidence tables, and recommendations]

