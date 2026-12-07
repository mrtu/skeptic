# ops

Runs Skeptic on the user's Mac as the launchd agent `dev.joao.skeptic` (DESIGN §4, D1).

| File | What it does |
|---|---|
| `dev.joao.skeptic.plist` | Agent template. `install.sh` fills in the `@NAME@` placeholders, XML-escaped |
| `install.sh [--dry-run] [--jar PATH] [--port N] [--no-wait]` | Builds the boot jar (`./gradlew :app:bootJar`) unless `--jar` names one, installs it, (re)loads the agent and waits until `bin/skeptic status` answers |
| `uninstall.sh [--dry-run]` | Unloads the agent, removes the plist and `~/.skeptic/app`. Keeps data, logs and config |

Both scripts are idempotent, never use `sudo` and refuse to run as root. `--dry-run` prints each step and changes nothing.

## Layout

```
~/Library/LaunchAgents/dev.joao.skeptic.plist
~/.skeptic/app/skeptic.jar          what launchd runs: java -jar skeptic.jar --server.port=N ...
~/.skeptic/app/recorder/BOOT-INF/   the same jar unpacked
~/.skeptic/logs/skeptic.log         application log (rolling)
~/.skeptic/logs/stderr.log          anything printed before logging starts
~/.skeptic/config                   port=N, read by bin/skeptic
~/.skeptic/                         skeptic.db, runs/, clones: untouched by install and uninstall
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
temporary directory, a fake `launchctl` on `PATH` and a hand-made boot jar: the dry run changes nothing and runs
nothing, the install is idempotent and writes a valid plist, uninstall keeps the data. `RecorderClasspathTest`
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
9. `bin/skeptic sync <N> --wait` for an open PR. Until the app serves `POST /api/session` it stops with
   "the app did not issue a session token": that is the expected result today (see the APP-6 report). Once it
   does, expect the stages to stream and `sync job ... SUCCEEDED`, then
   `ls ~/.skeptic/runs/<job id>/control/replay` shows `gh.jsonl`: the recorder ran from the unpacked jar.
10. Idempotence: run `ops/install.sh` again. Same output, exit code 0, a new pid in step 4.
11. Restart: `launchctl kickstart -k gui/$(id -u)/dev.joao.skeptic`, then `bin/skeptic status` answers again within
    a minute. Kill the java process (`kill <pid>`): launchd starts it again (KeepAlive).
12. `ops/uninstall.sh --dry-run` lists the steps and changes nothing. `ops/uninstall.sh` then prints
    `Skeptic uninstalled`. `bin/skeptic status` fails with "not reachable", the plist and `~/.skeptic/app` are
    gone, `~/.skeptic/skeptic.db`, `~/.skeptic/logs` and `~/.skeptic/config` are still there.
13. Reinstall with `ops/install.sh` to leave Skeptic running.
