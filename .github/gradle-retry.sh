#!/usr/bin/env bash
# Runs ./gradlew with the given arguments. If it fails only because a
# download failed (Maven Central answering 429 Too Many Requests, a server
# error or a timeout), it waits and tries again, up to 3 times in all.
# Any other failure, such as a test failing, fails at once.
set -uo pipefail

log=$(mktemp)
trap 'rm -f "$log"' EXIT
network='Could not (resolve|GET|HEAD|download)|Received status code (429|5[0-9][0-9])|Read timed out|Connect timed out|Connection reset'

for attempt in 1 2 3; do
  ./gradlew "$@" 2>&1 | tee "$log"
  status=${PIPESTATUS[0]}
  [ "$status" -eq 0 ] && exit 0
  grep -qE "$network" "$log" || exit "$status"
  [ "$attempt" -eq 3 ] && break
  wait=$((attempt * 60))
  echo "::warning::A download failed (attempt $attempt of 3); trying again in ${wait}s"
  sleep "$wait"
done
exit "$status"
