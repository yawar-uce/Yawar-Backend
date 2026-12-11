#!/usr/bin/env bash
# retry.sh <attempts> <seconds> <command...>: runs the command until it succeeds, at most <attempts> times, waiting
# <seconds> * <attempt> between two of them (15 s, then 30 s...). For what comes from outside the runner and fails for a
# moment: Docker Hub answers 504 to its token request and 429 to busy runner addresses. It exits with the code of the
# last attempt.
set -uo pipefail

attempts=${1:?usage: retry.sh <attempts> <seconds> <command...>}
seconds=${2:?usage: retry.sh <attempts> <seconds> <command...>}
shift 2
[ "$#" -gt 0 ] || { echo "usage: retry.sh <attempts> <seconds> <command...>" >&2; exit 2; }

attempt=1
until "$@"; do
  code=$?
  if [ "$attempt" -ge "$attempts" ]; then
    echo "::error::It failed $attempts times: $*"
    exit "$code"
  fi
  echo "::warning::Attempt $attempt of $attempts failed (exit $code), trying again in $((seconds * attempt)) s: $*"
  sleep $((seconds * attempt))
  attempt=$((attempt + 1))
done
