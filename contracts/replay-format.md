# Replay format

How `sync` records `gh` and `linear` calls and how the offline shims replay them inside a review run (DESIGN §6.1, §7.4). Owned by AI-1. Changes follow IMPLEMENTATION §8.4.

## Files

```
<run>/control/replay/gh.jsonl
<run>/control/replay/linear.jsonl
<run>/control/replay/blobs/<sha256>          stdout or stderr bodies over 64 KiB
<run>/control/bin/gh                         shim
<run>/control/bin/linear                     shim
<run>/control/bin/canary                     pre-flight canary helper
```

One JSONL file per CLI, one record per line, UTF-8, `\n` line ends. Records are append-only during `sync` and read-only afterwards. The run directory copy is made at job start from the PR head's sync recording.

## Record

```json
{
  "v": 1,
  "cli": "gh",
  "key": "5f1c…",
  "argv": ["pr", "view", "18287", "--json", "number,title,headRefOid"],
  "cwdRelative": ".",
  "stdin": null,
  "exit": 0,
  "stdout": {"text": "{\"number\":18287,…}\n"},
  "stderr": {"text": ""},
  "recordedAt": "2026-12-04T10:15:00Z",
  "durationMs": 412
}
```

| Field | Meaning |
|---|---|
| `v` | Format version. Shims refuse unknown versions |
| `cli` | `gh` or `linear` |
| `key` | Lookup key, see below |
| `argv` | Arguments after the executable name, exactly as received |
| `cwdRelative` | Working directory relative to the per-job clone root. Recorded for diagnosis, not part of the key |
| `stdin` | `null`, or a body as below when the call read stdin. Part of the key when present |
| `exit` | Exit status of the real CLI |
| `stdout`, `stderr` | A body: `{"text": "..."}` for valid UTF-8 up to 64 KiB, `{"b64": "..."}` for other bytes up to 64 KiB, or `{"blob": "<sha256>"}` for larger bodies stored under `blobs/` |

## Key

`key = sha256_hex(cli + "\0" + argv[0] + "\0" + argv[1] + … + "\0" + stdin_sha256_or_empty)`

- No normalisation: argument order, quoting and spelling must match exactly. The skill scripts are deterministic, which is what makes replay sound.
- Environment variables are not part of the key. `GH_REPO` and similar are fixed by the recorder and the shim.
- When two records share a key (the same call made twice during `sync`), the shim replays them in recorded order and then repeats the last one.

## Recorder (during `sync`)

- First on PATH, in front of the real CLI. Passes **read-only** verbs through and records them. The allow-list lives in `cli` (`GitHubCli`, `LinearCli`): for `gh`, `pr view|list|diff|checks|status`, `api` with GET only (no `-X`/`--method` other than GET, no `-f`/`-F`/`--input`), `search`, `repo view`, `auth status`. For `linear`, the read verbs the skill uses.
- Anything else exits 1 with `skeptic: recorder refused a non-read call: <cli> <argv…>` on stderr and is recorded with `"refused": true`.

## Shim (inside the sandbox)

1. Tries a TCP connection to `127.0.0.1:$SKEPTIC_CANARY_PORT` and ignores the result (DESIGN §7.4 canary). Inside a working sandbox it fails.
2. `gh auth status` always exits 0 with a fixed message.
3. Computes the key, looks it up, writes stdout and stderr bytes exactly and exits with the recorded status.
4. A missing key exits 1 with `skeptic: offline run, this call was not recorded at sync: <cli> <argv…>` on stderr, and appends the argv to `<run>/work/tmp/replay-misses.jsonl` so Skeptic can show it.

The shim is a small `python3 -I` script with no imports outside the standard library, so it runs under the sandbox's read rules.
