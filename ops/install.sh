#!/bin/sh
# Installs Skeptic under ~/.skeptic/app and (re)starts it as the launchd agent dev.joao.skeptic. Idempotent, no sudo.
#
# Usage: ops/install.sh [--dry-run] [--jar PATH] [--port N] [--no-wait]
#   --dry-run  print what would be done and change nothing
#   --jar      install this boot jar instead of building one with ./gradlew :app:bootJar
#   --port     the port to serve on (default: SKEPTIC_PORT, else port= in ~/.skeptic/config, else 7779)
#   --no-wait  don't wait for the app to answer after loading the agent
#
# Layout: ~/.skeptic/app/skeptic.jar (what launchd runs), ~/.skeptic/app/recorder (the jar unpacked, the plain
# classpath of the gh and linear recorder wrappers), ~/.skeptic/logs, ~/.skeptic/config (port=, read by
# bin/skeptic). The database and run directories stay in ~/.skeptic, which is made owner-only (0700).
# SKEPTIC_GRADLEW, SKEPTIC_START_TIMEOUT (seconds, default 120), SKEPTIC_STOP_TIMEOUT (seconds the old agent gets to
# exit, default 40) and SKEPTIC_BOOTSTRAP_PAUSE (seconds between bootstrap attempts, default 2) exist for tests.
set -eu

label=dev.joao.skeptic
ops_dir=$(cd "$(dirname "$0")" && pwd)
repo=$(dirname "$ops_dir")
gradlew=${SKEPTIC_GRADLEW:-$repo/gradlew}
start_timeout=${SKEPTIC_START_TIMEOUT:-120}
# Longer than launchd's 20 s exit timeout and the app's own up-to-20 s wait for running jobs
stop_timeout=${SKEPTIC_STOP_TIMEOUT:-40}
bootstrap_pause=${SKEPTIC_BOOTSTRAP_PAUSE:-2}
bootstrap_attempts=5

die() {
    echo "install.sh: $*" >&2
    exit 1
}

usage() {
    sed -n '2,8p' "$0" | sed 's/^# \{0,1\}//'
}

dry_run=false
wait_for_app=true
jar=
port=
while [ $# -gt 0 ]; do
    case $1 in
        --dry-run) dry_run=true ;;
        --no-wait) wait_for_app=false ;;
        --jar) [ $# -ge 2 ] || die "--jar needs a path"; jar=$2; shift ;;
        --jar=*) jar=${1#--jar=} ;;
        --port) [ $# -ge 2 ] || die "--port needs a number"; port=$2; shift ;;
        --port=*) port=${1#--port=} ;;
        -h | --help) usage; exit 0 ;;
        *) usage >&2; exit 64 ;;
    esac
    shift
done

[ "$(id -u)" != 0 ] || die "run as your own user, not root: the agent lives in your launchd domain"
case $HOME in
    /*) ;;
    *) die "HOME must be an absolute path" ;;
esac
case $HOME in
    *:*) die "HOME contains ':', which can't go in a Java classpath" ;;
esac

home_dir=$HOME/.skeptic
app_dir=$home_dir/app
log_dir=$home_dir/logs
config=$home_dir/config
agents_dir=$HOME/Library/LaunchAgents
plist=$agents_dir/$label.plist
domain=gui/$(id -u)
recorder_classpath=$app_dir/recorder/BOOT-INF/classes:$app_dir/recorder/BOOT-INF/lib/*

# Port: --port, SKEPTIC_PORT, the existing config, 7779
if [ -z "$port" ]; then
    port=${SKEPTIC_PORT:-}
fi
if [ -z "$port" ] && [ -f "$config" ]; then
    port=$(sed -n 's/^[[:space:]]*port[[:space:]]*=[[:space:]]*\([0-9]*\)[[:space:]]*$/\1/p' "$config" | tail -n 1)
fi
port=${port:-7779}
case $port in
    '' | *[!0-9]*) die "port must be a number: $port" ;;
esac
[ "$port" -ge 1 ] && [ "$port" -le 65535 ] || die "port out of range: $port"

# Java 25 or later. launchd doesn't see SDKMAN, so the plist names this java by its path.
if [ -n "${JAVA_HOME:-}" ] && [ -x "$JAVA_HOME/bin/java" ]; then
    java=$JAVA_HOME/bin/java
else
    java=$(command -v java || true)
fi
case $java in
    /*) ;;
    *) die "java not found: set JAVA_HOME or put Java 25 on PATH (sdk env)" ;;
esac
java_version=$("$java" -XshowSettings:properties -version 2>&1 | sed -n 's/^ *java.specification.version = \([0-9]*\).*/\1/p')
[ "${java_version:-0}" -ge 25 ] || die "$java is Java ${java_version:-unknown}, Skeptic needs 25 or later"

# The agent's PATH: where the tools the app runs were found, then the usual system directories
agent_path=
add_path() {
    case $1 in
        '' | *:*) return ;;
    esac
    case :$agent_path: in
        *:"$1":*) ;;
        *) agent_path=${agent_path:+$agent_path:}$1 ;;
    esac
}
for tool in gh git claude python3 linear; do
    found=$(command -v "$tool" 2>/dev/null || true)
    case $found in
        /*) add_path "$(dirname "$found")" ;;
    esac
done
for dir in /opt/homebrew/bin /usr/local/bin /usr/bin /bin /usr/sbin /sbin; do
    add_path "$dir"
done

say() {
    echo "$*"
}

# Runs a step, or only describes it with --dry-run
step() {
    description=$1
    shift
    if $dry_run; then
        say "would $description"
    else
        say "$description"
        "$@"
    fi
}

agent_loaded() {
    launchctl print "$domain/$label" >/dev/null 2>&1
}

agent_pid() {
    launchctl print "$domain/$label" 2>/dev/null | awk '$1 == "pid" && $2 == "=" { print $3; exit }'
}

build_jar() {
    "$gradlew" -p "$repo" --quiet :app:bootJar
    jar=$(ls -t "$repo"/modules/app/build/libs/app-*.jar 2>/dev/null | grep -v -e '-plain\.jar$' -e '-test-fixtures\.jar$' | head -n 1 || true)
    [ -n "$jar" ] || die "the build produced no boot jar in modules/app/build/libs"
}

check_jar() {
    [ -f "$jar" ] || die "no such jar: $jar"
    unzip -l "$jar" 'BOOT-INF/classes/dev/joao/skeptic/app/RecorderMain.class' >/dev/null 2>&1 \
        || die "$jar is not a Skeptic boot jar (no BOOT-INF/classes/dev/joao/skeptic/app/RecorderMain.class)"
}

# The new app in app.new: the jar, and the jar unpacked for the recorder wrappers, which start
# dev.joao.skeptic.app.RecorderMain with a plain -cp. A boot jar's nested jars can't go on a plain classpath.
stage() {
    rm -rf "$app_dir.new"
    mkdir -p "$app_dir.new"
    cp "$jar" "$app_dir.new/skeptic.jar"
    unzip -q "$app_dir.new/skeptic.jar" 'BOOT-INF/*' -d "$app_dir.new/recorder"
    check_recorder "$app_dir.new/recorder/BOOT-INF/classes:$app_dir.new/recorder/BOOT-INF/lib/*"
}

# Without arguments the recorder prints its usage and exits 2. Anything else means the class didn't load.
check_recorder() {
    set +e
    output=$("$java" -cp "$1" dev.joao.skeptic.app.RecorderMain 2>&1)
    status=$?
    set -e
    if [ "$status" -ne 2 ] || ! printf '%s\n' "$output" | grep -q '^usage: RecorderLauncher'; then
        printf '%s\n' "$output" >&2
        die "the recorder class doesn't start from the unpacked jar (exit $status)"
    fi
}

stop_agent() {
    if agent_loaded; then
        # A failed bootout is retried by waiting: the agent may already be on its way out
        launchctl bootout "$domain/$label" || echo "launchctl bootout failed, waiting for the agent to exit" >&2
        # bootout returns before the process is gone, and bootstrap fails while it's still there
        deadline=$(($(date +%s) + stop_timeout))
        while agent_loaded; do
            if [ "$(date +%s)" -ge "$deadline" ]; then
                echo "install.sh: the old agent is still loaded after $stop_timeout s, trying to load the new one anyway" >&2
                break
            fi
            sleep 0.2
        done
    fi
}

# launchctl bootstrap fails while the old agent is still exiting: try a few times before giving up
bootstrap_agent() {
    attempt=1
    while :; do
        if launchctl bootstrap "$domain" "$plist"; then
            return 0
        fi
        if [ "$attempt" -ge "$bootstrap_attempts" ]; then
            die "launchctl bootstrap $domain $plist failed $bootstrap_attempts times. The new app is installed but not running. Check 'launchctl print $domain/$label', run 'launchctl bootout $domain/$label' if it is still loaded, then run ops/install.sh again"
        fi
        echo "launchctl bootstrap failed (attempt $attempt of $bootstrap_attempts), retrying in $bootstrap_pause s" >&2
        sleep "$bootstrap_pause"
        attempt=$((attempt + 1))
    done
}

# ~/.skeptic holds the database, logs and run directories (review files, traces): owner-only
make_dirs() {
    mkdir -p "$home_dir"
    chmod 700 "$home_dir"
    mkdir -p "$app_dir" "$log_dir" "$agents_dir"
}

swap() {
    rm -rf "$app_dir.old"
    if [ -d "$app_dir" ]; then
        mv "$app_dir" "$app_dir.old"
    fi
    mv "$app_dir.new" "$app_dir"
    rm -rf "$app_dir.old"
}

write_config() {
    if [ -f "$config" ] && grep -q '^[[:space:]]*port[[:space:]]*=' "$config"; then
        awk -v port="$port" '/^[[:space:]]*port[[:space:]]*=/ { print "port=" port; next } { print }' "$config" \
            >"$config.new"
    else
        {
            if [ -f "$config" ]; then
                cat "$config"
            else
                echo "# Written by ops/install.sh. bin/skeptic reads the port from here."
            fi
            echo "port=$port"
        } >"$config.new"
    fi
    mv "$config.new" "$config"
}

write_plist() {
    JAVA=$java APP_DIR=$app_dir PORT=$port RECORDER_CLASSPATH=$recorder_classpath LOG_DIR=$log_dir \
        HOME_DIR=$home_dir AGENT_PATH=$agent_path awk '
        function xml(s) {
            gsub(/&/, "\\&amp;", s)
            gsub(/</, "\\&lt;", s)
            gsub(/>/, "\\&gt;", s)
            gsub(/"/, "\\&quot;", s)
            return s
        }
        function fill(line, key, value,    at, out) {
            out = ""
            while ((at = index(line, "@" key "@")) > 0) {
                out = out substr(line, 1, at - 1) value
                line = substr(line, at + length(key) + 2)
            }
            return out line
        }
        {
            line = $0
            line = fill(line, "JAVA", xml(ENVIRON["JAVA"]))
            line = fill(line, "APP_DIR", xml(ENVIRON["APP_DIR"]))
            line = fill(line, "PORT", xml(ENVIRON["PORT"]))
            line = fill(line, "RECORDER_CLASSPATH", xml(ENVIRON["RECORDER_CLASSPATH"]))
            line = fill(line, "LOG_DIR", xml(ENVIRON["LOG_DIR"]))
            line = fill(line, "HOME_DIR", xml(ENVIRON["HOME_DIR"]))
            line = fill(line, "PATH", xml(ENVIRON["AGENT_PATH"]))
            print line
        }' "$ops_dir/$label.plist" >"$plist.new"
    if command -v plutil >/dev/null 2>&1; then
        plutil -lint -s "$plist.new" || die "the generated plist is not valid"
    fi
    mv "$plist.new" "$plist"
}

wait_until_ready() {
    deadline=$(($(date +%s) + start_timeout))
    while :; do
        pid=$(agent_pid)
        if [ -n "$pid" ] && SKEPTIC_PORT=$port "$repo/bin/skeptic" status >/dev/null 2>&1; then
            say "Skeptic is running at http://127.0.0.1:$port (pid $pid, logs in $log_dir)"
            return 0
        fi
        if [ "$(date +%s)" -ge "$deadline" ]; then
            die "Skeptic didn't answer on port $port within $start_timeout s. Check $log_dir/stderr.log and $log_dir/skeptic.log"
        fi
        sleep 1
    done
}

say "Installing $label: port $port, java $java (Java $java_version)"
if [ -n "$jar" ]; then
    jar=$(cd "$(dirname "$jar")" && pwd)/$(basename "$jar")
    check_jar
    say "using $jar"
else
    step "build the boot jar: $gradlew -p $repo --quiet :app:bootJar" build_jar
    if ! $dry_run; then
        check_jar
        say "built $jar"
    fi
fi
step "create $home_dir (owner-only), $app_dir, $log_dir and $agents_dir" make_dirs
step "unpack the jar into $app_dir.new and check that the recorder class starts from it" stage
step "stop the running agent ($domain/$label), if loaded, waiting up to $stop_timeout s for it to exit" stop_agent
step "move $app_dir.new to $app_dir" swap
step "write port=$port to $config" write_config
step "write $plist (recorder classpath $recorder_classpath, PATH $agent_path)" write_plist
step "load the agent: launchctl bootstrap $domain $plist" bootstrap_agent
if $wait_for_app; then
    step "wait up to $start_timeout s for the app to answer on port $port" wait_until_ready
fi
if $dry_run; then
    say "Dry run: nothing was changed"
fi
