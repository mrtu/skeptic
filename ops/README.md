# ops

Runs Skeptic on the user's Mac as the launchd agent `dev.joao.skeptic` (DESIGN §4, D1).

| File | What it does |
|---|---|
| `dev.joao.skeptic.plist` | Agent template. `install.sh` fills in the `@NAME@` placeholders, XML-escaped |
| `install.sh [--dry-run] [--jar PATH] [--port N] [--no-wait]` | Builds the boot jar (`./gradlew :app:bootJar`) unless `--jar` names one, installs it, (re)loads the agent and waits until `bin/skeptic status` answers |
| `uninstall.sh [--dry-run]` | Unloads the agent, removes the plist, `~/.skeptic/app` and what a stopped install left (`app.new`, `app.old`, `config.new`). Keeps data, logs and config |

Both scripts are idempotent, never use `sudo` and refuse to run as root. `--dry-run` prints each step and changes nothing.

- **Stopping the old agent:** `install.sh` waits up to 60 seconds for it to exit after `launchctl bootout`, longer
  than the plist's 45-second `ExitTimeOut` (launchd's SIGKILL) and the app's own wait for running jobs. It then tries
  `launchctl bootstrap` up to 5 times, 2 seconds apart, and stops with the commands that fix a stuck agent if all
  fail.
- **Uninstall:** if `launchctl bootout` fails, or the agent is still loaded 60 seconds later, `uninstall.sh` stops
  and removes nothing, so the plist and jar never disappear under a running agent.
- **Permissions:** `install.sh` makes `~/.skeptic` owner-only (0700) on every run: it holds the database, the logs
  and the run directories with review files and traces.
- **Stopping the app:** the plist sets `ExitTimeOut` to 45 seconds. On SIGTERM the app gives running jobs 5 seconds
  to end as INTERRUPTED, then stops every `claude` (SIGTERM, SIGKILL 10 seconds later) while the queue waits up to
  30 seconds for the handlers (F5-3).
- **Pre-flight canary:** the plist passes `--skeptic.review.preflight-at-start-up=true`, so the app runs the canary
  at start-up when the ledger has no result for the installed `claude` and settings template (DESIGN §7.4). A failed
  result is not retried at each start, since each run costs money: `bin/skeptic preflight` runs it again. Reviews
  are refused until a canary has passed.
- **Settings schema:** the app reads the Claude settings schema bundled in its jar, so it needs nothing from the
  repository at run time.

`SKEPTIC_STOP_TIMEOUT`, `SKEPTIC_BOOTSTRAP_PAUSE` and `SKEPTIC_START_TIMEOUT` (seconds) exist for tests.

## Layout

```
~/Library/LaunchAgents/dev.joao.skeptic.plist
~/.skeptic/app/skeptic.jar          what launchd runs: java -jar skeptic.jar --server.port=N ...
~/.skeptic/app/recorder/BOOT-INF/   the same jar unpacked
~/.skeptic/logs/skeptic.log         application log (rolling)
~/.skeptic/logs/stderr.log          anything printed before logging starts
~/.skeptic/config                   port=N, read by bin/skeptic
~/.skeptic/preflight.jsonl          pre-flight canary results, read by the review gate
~/.skeptic/                         skeptic.db, runs/, clones: untouched by install and uninstall. Mode 0700
```

The `gh` and `linear` recorder wrappers that sync generates start `dev.joao.skeptic.app.RecorderMain` with a plain
`java -cp`, which can't load classes nested inside a boot jar. The install unpacks the jar next to it and passes
`--skeptic.sync.recorder-classpath=~/.skeptic/app/recorder/BOOT-INF/classes:~/.skeptic/app/recorder/BOOT-INF/lib/*`.
Before it touches the running install it checks that the class starts from the unpacked copy.

The plist names the `java` that `install.sh` found (`JAVA_HOME`, else `PATH`, Java 25 or later), because launchd
doesn't see SDKMAN. Its `PATH` holds the directories where `gh`, `git`, `claude`, `python3` and `linear` were found
at install time, then the system directories. Reinstall after moving any of them.

The port comes from `--port`, else `SKEPTIC_PORT`, else `port=` in `~/.skeptic/config`, else 7779. The install
writes it to the config, so `bin/skeptic` finds the app.

## Tests

`modules/app/src/test/java/dev/joao/skeptic/app/cli/InstallScriptTest.java` runs both scripts with `HOME` in a
temporary directory, a fake `launchctl` on `PATH` (it can fail bootstraps and bootouts and exit slowly, see
`FakeMac`), `fixtures/workflows/claude` as `claude` and a hand-made boot jar: the dry run changes nothing and runs
nothing, the install is idempotent and writes a valid plist, uninstall keeps the data and removes nothing when the
unload fails. One test starts the installed app from the unpacked jar with the plist's arguments, working directory
and `PATH`, and checks that it registers the review handler and runs the start-up canary. `RecorderClasspathTest`
runs a sync whose skill script calls `gh` through the generated recorder wrapper, with the classpath the install
wrote. No test touches the real `~/.skeptic` or launchd.

## Manual install check

For the coordinator, on the Mac that runs Skeptic. Uses the real `~/.skeptic` and launchd.

1. `source "$HOME/.sdkman/bin/sdkman-init.sh" && sdk env` in the repository, then `java -version` shows 25.
2. `ops/install.sh --dry-run`. Expect a list of `would ...` lines ending in `Dry run: nothing was changed`, and
   `ls ~/Library/LaunchAgents/dev.joao.skeptic.plist` still fails if Skeptic was never installed.
3. Stop any `./gradlew :app:bootRun` on port 7779, then `ops/install.sh`. Expect the build, the steps, then
   `Skeptic is running at http://127.0.0.1:7779 (pid N, logs in ~/.skeptic/logs)`. Exit code 0.
4. `launchctl print gui/$(id -u)/dev.joao.skeptic | grep -E 'state|pid'` shows `state = running` and a pid.
5. `plutil -lint ~/Library/LaunchAgents/dev.joao.skeptic.plist` says OK. `cat ~/.skeptic/config` shows `port=7779`.
6. `bin/skeptic status` prints `Skeptic 0.0.1-SNAPSHOT is running at http://127.0.0.1:7779`. Open
   http://127.0.0.1:7779 in the browser: the UI loads.
7. `ls ~/.skeptic/app ~/.skeptic/logs` shows `recorder skeptic.jar` and `skeptic.log stderr.log`.
8. The recorder classpath: run
   `java -cp "$HOME/.skeptic/app/recorder/BOOT-INF/classes:$HOME/.skeptic/app/recorder/BOOT-INF/lib/*" dev.joao.skeptic.app.RecorderMain`.
   Expect `usage: RecorderLauncher ...` and exit code 2.
9. `cat ~/.skeptic/preflight.jsonl` shows a result for the installed `claude --version` within a minute or two of
   the start (the start-up canary, a short Haiku run: record its cost in `docs/COSTS.md`). If it failed,
   `grep -i pre-flight ~/.skeptic/logs/skeptic.log` says which checks, and `bin/skeptic preflight` runs it again.
   `stat -f %Sp ~/.skeptic` shows `drwx------`.
10. `bin/skeptic sync <N> --wait` for an open PR. Until the app serves `POST /api/session` it stops with
   "the app did not issue a session token": that is the expected result today (see the APP-6 report). Once it
   does, expect the stages to stream and `sync job ... SUCCEEDED`, then
   `ls ~/.skeptic/runs/<job id>/control/replay` shows `gh.jsonl`: the recorder ran from the unpacked jar.
11. Idempotence: run `ops/install.sh` again. Same output, exit code 0, a new pid in step 4.
12. Restart: `launchctl kickstart -k gui/$(id -u)/dev.joao.skeptic`, then `bin/skeptic status` answers again within
    a minute. Kill the java process (`kill <pid>`): launchd starts it again (KeepAlive).
13. `ops/uninstall.sh --dry-run` lists the steps and changes nothing. `ops/uninstall.sh` then prints
    `Skeptic uninstalled`. `bin/skeptic status` fails with "not reachable", the plist and `~/.skeptic/app` are
    gone, `~/.skeptic/skeptic.db`, `~/.skeptic/logs` and `~/.skeptic/config` are still there.
14. Reinstall with `ops/install.sh` to leave Skeptic running.
