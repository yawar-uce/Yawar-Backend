#!/bin/sh
# Starts Mosquitto with accounts and topic permissions built from the environment (compose: deploy/local/.env,
# Kubernetes: the Secret mosquitto-secrets), so that no credential is stored in the repository or in an image.
#   MQTT_INGESTOR_USER / MQTT_INGESTOR_PASSWORD  ms-cold-chain: reads the readings (and the broker uptime for the probe)
#   MQTT_SENSOR_USER / MQTT_SENSOR_PASSWORD      the sensors and the simulator: write readings, read nothing
# Anything not listed in the ACL is denied. A missing variable stops the container instead of starting an open broker.
set -eu

: "${MQTT_INGESTOR_USER:?MQTT_INGESTOR_USER is required}"
: "${MQTT_INGESTOR_PASSWORD:?MQTT_INGESTOR_PASSWORD is required}"
: "${MQTT_SENSOR_USER:?MQTT_SENSOR_USER is required}"
: "${MQTT_SENSOR_PASSWORD:?MQTT_SENSOR_PASSWORD is required}"

passwd=/tmp/yawar-passwd
acl=/tmp/yawar-acl

mosquitto_passwd -b -c "$passwd" "$MQTT_INGESTOR_USER" "$MQTT_INGESTOR_PASSWORD"
mosquitto_passwd -b "$passwd" "$MQTT_SENSOR_USER" "$MQTT_SENSOR_PASSWORD"

cat > "$acl" <<EOF
user $MQTT_INGESTOR_USER
topic read yawar/coldchain/+/temp
topic read \$SYS/broker/uptime

user $MQTT_SENSOR_USER
topic write yawar/coldchain/+/temp
EOF

# Started as root (compose) the broker drops to the mosquitto user and must be able to read both files; as a
# non-root user (Kubernetes securityContext) the files already belong to it.
if [ "$(id -u)" = "0" ]; then
  chown mosquitto:mosquitto "$passwd" "$acl"
fi
chmod 600 "$passwd" "$acl"

exec mosquitto -c /mosquitto/config/mosquitto.conf
