#!/bin/sh
# Stops the launchd agent dev.joao.skeptic and removes it and ~/.skeptic/app. Idempotent, no sudo.
# Keeps the database, run directories, logs and config in ~/.skeptic.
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
        -h | --help) sed -n '2,5p' "$0" | sed 's/^# \{0,1\}//'; exit 0 ;;
        *) sed -n '5p' "$0" | sed 's/^# //' >&2; exit 64 ;;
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

stop_agent() {
    if launchctl print "$domain/$label" >/dev/null 2>&1; then
        launchctl bootout "$domain/$label" || true
    fi
}

step "stop and unload the agent ($domain/$label), if loaded" stop_agent
step "remove $plist" rm -f "$plist" "$plist.new"
step "remove $home_dir/app" rm -rf "$home_dir/app" "$home_dir/app.new" "$home_dir/app.old"
if $dry_run; then
    echo "Dry run: nothing was changed"
else
    echo "Skeptic uninstalled. Data, logs and config are still in $home_dir."
fi
