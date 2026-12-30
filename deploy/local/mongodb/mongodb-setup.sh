#!/bin/sh
# Runs mongodb-setup.js until it succeeds (YAW-406). mongod needs a while to answer, and on an empty volume the image
# first starts a temporary server without replication to create the administrator: the script fails there and is
# simply tried again when the real server is up.
set -eu

attempt=0
while [ "$attempt" -lt 90 ]; do
  attempt=$((attempt + 1))
  if mongosh --quiet --nodb --file "$(dirname "$0")/mongodb-setup.js" > /dev/null 2>&1; then
    echo "MongoDB: replica set rs0 and the account of ms-campaigns are ready (attempt $attempt)."
    exit 0
  fi
  sleep 2
done
echo "error: MongoDB was not set up after $attempt attempts; the health check stays red." >&2
exit 1
