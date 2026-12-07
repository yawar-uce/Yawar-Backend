#!/usr/bin/env bash
# Moves the images verified in qa (account A) to production (account B) with the same digests. The two accounts never
# share credentials: qa saves the images into a directory (a workflow artifact) and production pushes them.
#
# Usage: image-bundle.sh export <dir> <backend-tags-file> <web-tag>
#        (<backend-tags-file>: "<service>\t<tag>" lines of resolve-image-tags.sh: each service keeps its own tag, YAW-224)
#        image-bundle.sh import <dir>
# Env:   REGISTRY (of the current account), AWS_REGION and the AWS credentials. SKOPEO overrides the command (tests).
set -euo pipefail

REGISTRY=${REGISTRY:?REGISTRY is required}
read -ra skopeo <<<"${SKOPEO:-skopeo}"
backend_images=(config-server discovery-service api-gateway ms-donors samba-ad)
action=${1:-}
dir=${2:?usage: $0 <export|import> <dir> [backend-tags-file web-tag]}

login() {
  [ -n "${SKIP_LOGIN:-}" ] ||
    aws ecr get-login-password | "${skopeo[@]}" login --username AWS --password-stdin "$REGISTRY"
}
digest_of() { "${skopeo[@]}" inspect --format '{{.Digest}}' "docker://$1"; }

case $action in
  export)
    tags_file=${3:?backend tags file} web_tag=${4:?web tag}
    login
    mkdir -p "$dir"
    : >"$dir/images.tsv"
    for name in "${backend_images[@]}" web; do
      if [ "$name" = web ]; then
        t=$web_tag
      else
        t=$(awk -F'\t' -v n="$name" '$1 == n {print $2}' "$tags_file")
        [ -n "$t" ] || { echo "::error::$tags_file has no tag for $name" >&2; exit 1; }
      fi
      ref="$REGISTRY/yawar/$name:$t"
      digest=$(digest_of "$ref")
      "${skopeo[@]}" copy --preserve-digests "docker://$ref" "dir:$dir/$name"
      printf '%s\t%s\t%s\n' "$name" "$t" "$digest" >>"$dir/images.tsv"
      echo "saved yawar/$name:$t $digest"
    done
    ;;
  import)
    [ -s "$dir/images.tsv" ] || { echo "::error::$dir has no images.tsv" >&2; exit 1; }
    login
    while IFS=$'\t' read -r name t digest; do
      ref="$REGISTRY/yawar/$name:$t"
      if present=$(digest_of "$ref" 2>/dev/null); then
        echo "yawar/$name:$t is already in the registry"
      else
        "${skopeo[@]}" copy --preserve-digests "dir:$dir/$name" "docker://$ref" </dev/null
        present=$(digest_of "$ref")
      fi
      [ "$present" = "$digest" ] || { echo "::error::yawar/$name:$t has digest $present, qa verified $digest" >&2; exit 1; }
      echo "yawar/$name:$t $digest (same as qa)"
    done <"$dir/images.tsv"
    ;;
  *) echo "usage: $0 <export|import> <dir> [backend-tags-file web-tag]" >&2; exit 2 ;;
esac
