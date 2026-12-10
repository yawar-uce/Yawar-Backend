#!/usr/bin/env bash
# Checks that every JAR built by Maven is a valid, complete archive and writes its SHA-256 (YAW-226).
#   - every JAR: the ZIP test (CRC of every entry) passes and META-INF/MANIFEST.MF exists;
#   - Spring Boot JARs (Main-Class of the Boot loader): Start-Class is set, its class is inside BOOT-INF/classes and
#     every nested library in BOOT-INF/lib passes the ZIP test too.
# The valid JARs are copied to <out-dir> with a SHA256SUMS file, which is checked again at the end.
#
# Usage (repository root, after "mvnw package/verify"): .github/scripts/verify-jars.sh <out-dir> [module ...]
set -euo pipefail

out=${1:?usage: $0 <out-dir> [module ...]}
shift
if [ $# -gt 0 ]; then modules=("$@"); else mapfile -t modules < <(for p in */pom.xml; do dirname "$p"; done); fi
mkdir -p "$out"
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT

summary() { echo "$1" >>"${GITHUB_STEP_SUMMARY:-/dev/null}"; }
summary "### JAR integrity (YAW-226)"
summary ""
summary "| JAR | Kind | SHA-256 |"
summary "|---|---|---|"

failed=()
count=0
for module in "${modules[@]}"; do
  for jar in "$module"/target/*.jar; do
    [ -f "$jar" ] || continue
    case $jar in *-sources.jar | *-javadoc.jar | *-tests.jar | *.original) continue ;; esac
    name=$(basename "$jar")
    problem=""
    if ! unzip -tq "$jar" >/dev/null 2>&1; then
      problem="the ZIP test fails (truncated or corrupt archive)"
    elif ! unzip -p "$jar" META-INF/MANIFEST.MF >"$work/manifest" 2>/dev/null; then
      problem="no META-INF/MANIFEST.MF"
    fi
    kind=library
    if [ -z "$problem" ] && grep -q '^Main-Class: org.springframework.boot.loader' "$work/manifest"; then
      kind="Spring Boot"
      start=$(sed -n 's/^Start-Class: *//p' "$work/manifest" | tr -d '\r')
      if [ -z "$start" ]; then
        problem="Spring Boot JAR without Start-Class"
      elif ! unzip -l "$jar" "BOOT-INF/classes/${start//.//}.class" >/dev/null 2>&1; then
        problem="Start-Class $start is not in BOOT-INF/classes"
      else
        rm -rf "${work:?}/lib" && mkdir -p "$work/lib"
        unzip -q "$jar" 'BOOT-INF/lib/*' -d "$work/lib" 2>/dev/null || true
        for nested in "$work"/lib/BOOT-INF/lib/*.jar; do
          [ -f "$nested" ] || continue
          unzip -tq "$nested" >/dev/null 2>&1 || { problem="nested library $(basename "$nested") is corrupt"; break; }
        done
      fi
    fi
    if [ -n "$problem" ]; then
      echo "::error::$jar: $problem"
      failed+=("$jar")
      summary "| \`$name\` | $kind | **INVALID**: $problem |"
      continue
    fi
    cp "$jar" "$out/$name"
    sum=$(sha256sum "$jar" | cut -d' ' -f1)
    summary "| \`$name\` | $kind | \`${sum:0:16}…\` |"
    echo "ok   $jar ($kind)"
    count=$((count + 1))
  done
done

if [ ${#failed[@]} -gt 0 ]; then
  echo "::error::Invalid JARs: ${failed[*]}"
  exit 1
fi
if [ "$count" -eq 0 ]; then
  # The monorepo build (YAW-224) skips Maven when no Java module changed.
  echo "No JAR under <module>/target: nothing built in this run, nothing to verify."
  summary "| (none) | no Java module was built | |"
  exit 0
fi
(cd "$out" && sha256sum -- *.jar >SHA256SUMS && sha256sum --quiet -c SHA256SUMS)
echo "$count JARs verified; checksums in $out/SHA256SUMS"
