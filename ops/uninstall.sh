#!/bin/sh
# Stops the launchd agent dev.joao.skeptic and removes it and ~/.skeptic/app. Idempotent, no sudo.
# Keeps the database, run directories, logs and config in ~/.skeptic.
# Fails, and removes nothing, when the agent can't be unloaded: the plist and jar stay under a running agent.
# SKEPTIC_STOP_TIMEOUT (seconds the agent gets to exit, default 40) exists for tests.
#
# Usage: ops/uninstall.sh [--dry-run]
set -eu

label=dev.joao.skeptic

die() {
    echo "uninstall.sh: $*" >&2
    exit 1
}

dry_run=false
while [ $# -gt 0 ]; do
    case $1 in
        --dry-run) dry_run=true ;;
        -h | --help) sed -n '2,7p' "$0" | sed 's/^# \{0,1\}//'; exit 0 ;;
        *) sed -n '7p' "$0" | sed 's/^# //' >&2; exit 64 ;;
    esac
    shift
done

[ "$(id -u)" != 0 ] || die "run as your own user, not root"
case $HOME in
    /*) ;;
    *) die "HOME must be an absolute path" ;;
esac

home_dir=$HOME/.skeptic
plist=$HOME/Library/LaunchAgents/$label.plist
domain=gui/$(id -u)
stop_timeout=${SKEPTIC_STOP_TIMEOUT:-40}

step() {
    description=$1
    shift
    if $dry_run; then
        echo "would $description"
    else
        echo "$description"
        "$@"
    fi
}

agent_loaded() {
    launchctl print "$domain/$label" >/dev/null 2>&1
}

stop_agent() {
    if agent_loaded; then
        launchctl bootout "$domain/$label" \
            || die "launchctl bootout $domain/$label failed, so nothing was removed. Stop the agent (launchctl print $domain/$label shows it), then run ops/uninstall.sh again"
        deadline=$(($(date +%s) + stop_timeout))
        while agent_loaded; do
            if [ "$(date +%s)" -ge "$deadline" ]; then
                die "the agent $domain/$label is still loaded $stop_timeout s after bootout, so nothing was removed. Run ops/uninstall.sh again once it has stopped"
            fi
            sleep 0.2
        done
    fi
}

step "stop and unload the agent ($domain/$label), if loaded" stop_agent
step "remove $plist" rm -f "$plist" "$plist.new"
step "remove $home_dir/app and what a stopped install left" \
    rm -rf "$home_dir/app" "$home_dir/app.new" "$home_dir/app.old" "$home_dir/config.new"
if $dry_run; then
    echo "Dry run: nothing was changed"
else
    echo "Skeptic uninstalled. Data, logs and config are still in $home_dir."
fi
