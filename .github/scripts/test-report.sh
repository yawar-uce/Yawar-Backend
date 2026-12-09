#!/usr/bin/env bash
# Test report of a CI run (YAW-224). The parsing is in test-report.py; this wrapper adds the sticky pull request comment.
#   test-report.sh jobs  <jobs.jsonl> [--release-part true|false] [--stack true|false]
#   test-report.sh tests <reports-dir> [--max-skipped N]
#   test-report.sh comment <owner/repo> <pr-number> <markdown-file>   (creates or updates the one comment with the marker)
set -euo pipefail

here=$(cd "$(dirname "$0")" && pwd)
marker="<!-- yawar-test-report -->"

case "${1:-}" in
  jobs | tests) exec python3 -I "$here/test-report.py" "$@" ;;
  comment)
    repo=${2:?owner/repo}
    pr=${3:?pull request number}
    file=${4:?markdown file}
    body=$(mktemp)
    trap 'rm -f "$body"' EXIT
    { echo "$marker"; cat "$file"; } >"$body"
    id=$(gh api --paginate "repos/$repo/issues/$pr/comments" --jq ".[] | select(.body | contains(\"$marker\")) | .id" | head -1)
    if [ -n "$id" ]; then
      gh api --method PATCH "repos/$repo/issues/comments/$id" -F body=@"$body" --silent
      echo "Updated comment $id"
    else
      gh api --method POST "repos/$repo/issues/$pr/comments" -F body=@"$body" --silent
      echo "Created the comment"
    fi
    ;;
  *)
    echo "usage: test-report.sh jobs|tests|comment ..." >&2
    exit 2
    ;;
esac
