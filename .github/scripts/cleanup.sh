#!/usr/bin/env bash
# Frees the storage of the repository (YAW-227):
#   - workflow artifacts older than KEEP_DAYS, except the names in KEEP_ARTIFACTS (production still needs them);
#   - Actions caches not used for KEEP_DAYS;
#   - the assets (.exe, .apk, JARs) of every release but the newest KEEP_RELEASES. Tags and notes stay, so every
#     version can be rebuilt from its tag.
#
# Env: GH_TOKEN, GITHUB_REPOSITORY, KEEP_DAYS (7), KEEP_RELEASES (5), KEEP_ARTIFACTS ("verified-images"),
#      DRY_RUN ("true" lists without deleting)
set -euo pipefail

repo=${GITHUB_REPOSITORY:?GITHUB_REPOSITORY is required}
keep_days=${KEEP_DAYS:-7}
keep_releases=${KEEP_RELEASES:-5}
read -ra keep_artifacts <<<"${KEEP_ARTIFACTS:-verified-images}"
dry_run=${DRY_RUN:-false}
cutoff=$(date -u -d "-$keep_days days" +%Y-%m-%dT%H:%M:%SZ)

freed=0
deleted=0
remove() { # <api path> <bytes> <label>
  echo "delete $3 ($(( $2 / 1048576 )) MiB)"
  if [ "$dry_run" != true ]; then gh api -X DELETE "$1" >/dev/null; fi
  freed=$((freed + $2))
  deleted=$((deleted + 1))
}
kept() { local n; for n in "${keep_artifacts[@]}"; do [ "$1" = "$n" ] && return 0; done; return 1; }

echo "== artifacts created before $cutoff"
while IFS=$'\t' read -r id name created size; do
  [ -n "$id" ] || continue
  if [[ $created < $cutoff ]] && ! kept "$name"; then remove "repos/$repo/actions/artifacts/$id" "$size" "artifact $name ($created)"; fi
done < <(gh api --paginate "repos/$repo/actions/artifacts?per_page=100" \
  --jq '.artifacts[] | select(.expired | not) | [.id, .name, .created_at, .size_in_bytes] | @tsv')

echo "== caches not used since $cutoff"
while IFS=$'\t' read -r id key used size; do
  [ -n "$id" ] || continue
  if [[ $used < $cutoff ]]; then remove "repos/$repo/actions/caches/$id" "$size" "cache $key ($used)"; fi
done < <(gh api --paginate "repos/$repo/actions/caches?per_page=100" \
  --jq '.actions_caches[] | [.id, .key, .last_accessed_at, .size_in_bytes] | @tsv')

echo "== assets of the releases older than the newest $keep_releases"
gh api --paginate "repos/$repo/releases?per_page=100" --jq '.[] | [.id, .tag_name, .created_at] | @tsv' |
  sort -t$'\t' -k3,3r | tail -n +"$((keep_releases + 1))" >"${RUNNER_TEMP:-/tmp}/old-releases.tsv"
while IFS=$'\t' read -r id tag _; do
  [ -n "$id" ] || continue
  while IFS=$'\t' read -r asset name size; do
    [ -n "$asset" ] || continue
    remove "repos/$repo/releases/assets/$asset" "$size" "asset $name of $tag"
  done < <(gh api --paginate "repos/$repo/releases/$id/assets?per_page=100" --jq '.[] | [.id, .name, .size] | @tsv')
done <"${RUNNER_TEMP:-/tmp}/old-releases.tsv"

verb=$([ "$dry_run" = true ] && echo "would free" || echo "freed")
echo "$deleted items, $verb $((freed / 1048576)) MiB"
{
  echo "### Storage cleanup (YAW-227)"
  echo
  echo "$deleted items deleted$([ "$dry_run" = true ] && echo " (dry run: nothing deleted)"), $verb $((freed / 1048576)) MiB."
  echo "Kept: artifacts newer than $keep_days days and \`${keep_artifacts[*]}\`, the assets of the newest $keep_releases releases, every tag."
} >>"${GITHUB_STEP_SUMMARY:-/dev/null}"
