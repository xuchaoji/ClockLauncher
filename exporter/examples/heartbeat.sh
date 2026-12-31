#!/bin/sh
# A foreground worker publishing its own heartbeat; no service discovery.
set -eu
umask 077
dir=${1:?Usage: sh examples/heartbeat.sh INPUT_DIR [COUNT]}
case "$dir" in /*) ;; *) dir=$PWD/$dir ;; esac
test -d "$dir"
limit=${2:-3}
case "$limit" in ''|*[!0-9]*) exit 2 ;; esac
start=$(date +%s)
done_count=0
while [ "$done_count" -lt "$limit" ]; do
    done_count=$((done_count + 1))
    now=$(date +%s)
    tmp=$(mktemp "$dir/.demo.XXXXXXXX")
    printf '{"id":"demo","name":"Demo worker","status":"healthy","updatedAt":%s,"uptimeSeconds":%s,"metrics":{"completed":%s}}\n' \
      "$now" "$((now - start))" "$done_count" > "$tmp"
    mv -fT "$tmp" "$dir/demo.json"
    if [ "$done_count" -lt "$limit" ]; then sleep 10; fi
done
