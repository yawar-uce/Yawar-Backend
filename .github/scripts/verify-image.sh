#!/usr/bin/env bash
# Checks that a Spring Boot image (layers extracted with "jarmode=tools extract", JarLauncher entry point) holds a
# complete application (YAW-226): the manifest with Start-Class, that class in BOOT-INF/classes, at least one library
# and every library passing the ZIP test. Images that do not start the JarLauncher (samba-ad) are skipped.
#
# Usage: .github/scripts/verify-image.sh <image>
set -euo pipefail

image=${1:?usage: $0 <image>}
entrypoint=$(docker image inspect --format '{{json .Config.Entrypoint}}' "$image")
case $entrypoint in
  *JarLauncher*) ;;
  *) echo "skip $image: not a Spring Boot image"; exit 0 ;;
esac
workdir=$(docker image inspect --format '{{.Config.WorkingDir}}' "$image")

work=$(mktemp -d)
cid=$(docker create "$image")
trap 'docker rm -f "$cid" >/dev/null 2>&1 || true; rm -rf "$work"' EXIT
docker cp "$cid:${workdir:-/app}/." "$work/app"

fail() { echo "::error::$image: $1"; exit 1; }
manifest=$work/app/META-INF/MANIFEST.MF
[ -f "$manifest" ] || fail "no META-INF/MANIFEST.MF in ${workdir:-/app}"
start=$(sed -n 's/^Start-Class: *//p' "$manifest" | tr -d '\r')
[ -n "$start" ] || fail "the manifest has no Start-Class"
[ -f "$work/app/BOOT-INF/classes/${start//.//}.class" ] || fail "Start-Class $start is not in BOOT-INF/classes"
[ -f "$work/app/org/springframework/boot/loader/launch/JarLauncher.class" ] || fail "the Spring Boot loader is missing"
shopt -s nullglob
libs=("$work"/app/BOOT-INF/lib/*.jar)
[ ${#libs[@]} -gt 0 ] || fail "BOOT-INF/lib is empty"
for lib in "${libs[@]}"; do
  unzip -tq "$lib" >/dev/null 2>&1 || fail "library $(basename "$lib") is corrupt"
done
echo "ok   $image: Start-Class $start, ${#libs[@]} libraries, id $(docker image inspect --format '{{.Id}}' "$image")"
