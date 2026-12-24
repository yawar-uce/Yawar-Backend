#!/bin/sh
# Entrypoint of the mongodb service (YAW-406): refuses to start without its two passwords, then runs the image's own
# entrypoint with mongod as a replica set of one node.
#
# Why a replica set: ms-campaigns writes its state and its outbox message in one transaction, and a standalone MongoDB
# has no transactions. Why a key file: with access control a replica set member must have one, even when it is alone.
# The key is derived from the administrator password, so nothing has to be kept between starts and it is never the same
# in two environments.
#
# Why before the image's entrypoint: the image creates the administrator only on an EMPTY data directory, and with an
# empty password it creates none and starts WITHOUT access control. Refusing here leaves the data directory untouched.
set -eu

for name in MONGO_INITDB_ROOT_PASSWORD CAMPAIGNS_DB_PASSWORD; do
  eval "value=\${$name:-}"
  if [ -z "$value" ]; then
    echo "error: $name is empty. Set MONGO_ADMIN_PASSWORD and CAMPAIGNS_DB_PASSWORD in deploy/local/.env (see .env.example)." >&2
    echo "MongoDB is not started: its data directory was not touched." >&2
    exit 64
  fi
done

key=${MONGODB_KEY_FILE:-/tmp/yawar-mongodb-keyfile}
# Written beside the key file and moved over it: a container that restarts still has the read-only key file of its last
# start, which cannot be opened for writing (not even by root in /tmp, where it belongs to another user).
new=$(mktemp "$key.XXXXXX")
printf '%s' "$MONGO_INITDB_ROOT_PASSWORD" | sha256sum | cut -d' ' -f1 > "$new"
chmod 400 "$new"
# The image's entrypoint drops from root to the user mongodb, who must own the key file.
if [ "$(id -u)" = 0 ]; then
  chown mongodb:mongodb "$new"
fi
mv -f "$new" "$key"

# Initiates the replica set and creates the account of ms-campaigns once mongod answers; it changes nothing that is
# already there. In the background: the image's entrypoint must stay the main process.
/bin/sh "$(dirname "$0")/mongodb-setup.sh" &

# 0.25 GB is the smallest cache WiredTiger accepts; the default would be half of the memory of the HOST minus 1 GB,
# whatever the limit of the container says.
exec docker-entrypoint.sh mongod --replSet rs0 --keyFile "$key" --bind_ip_all --wiredTigerCacheSizeGB 0.25 "$@"
