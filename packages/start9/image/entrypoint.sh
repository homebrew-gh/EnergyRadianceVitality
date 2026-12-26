#!/bin/sh
# Run the ERV server CLI with the data folder on the package volume.
# `erv-run serve` is the daemon; the StartOS actions use the same wrapper for
# bootstrap, reclaim, backup and restore (those need the server stopped: one process per folder).
set -eu
: "${ERV_DATA:=/data/server}"
mkdir -p "$ERV_DATA"
chmod 700 "$ERV_DATA"
export ERV_DATA
exec /usr/local/bin/erv "$@"
