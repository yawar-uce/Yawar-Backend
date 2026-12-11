#!/usr/bin/env bash
# Fails when a tracked *.sh is not executable in Git (mode 100755): scripts run by path would stop with "Permission
# denied" (editing from Windows can drop the bit). Symbolic links (120000) are skipped: their target is checked.
set -euo pipefail

bad=$(git ls-files --stage -- '*.sh' | awk -F'\t' '{ split($1, meta, " "); if (meta[1] != "100755" && meta[1] != "120000") print $2 }')
if [ -n "$bad" ]; then
  echo "::error::Shell scripts without the executable bit (fix: git update-index --chmod=+x <file>):"
  echo "$bad"
  exit 1
fi
echo "All tracked shell scripts are executable."
