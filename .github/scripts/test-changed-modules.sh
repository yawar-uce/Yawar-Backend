#!/usr/bin/env bash
# Tests of changed-modules.sh --maven (YAW-307): the list goes to "mvnw -pl <list> -am -amd", where -am adds the
# dependencies of the named modules only. A module that depends on a changed one (saga-e2e-tests on ms-inventory and
# ms-distribution) must therefore be named too, or its other dependencies stay out of the build and cannot be
# resolved. Runs on a throwaway repository with modules a, b, c and e2e (e2e depends on a and b).
set -euo pipefail

script=$(cd "$(dirname "$0")" && pwd)/changed-modules.sh
tmp=$(mktemp -d)
trap 'rm -rf "$tmp"' EXIT
failures=0

eq() { # <name> <expected> <actual>
  if [ "$2" = "$3" ]; then echo "PASS $1"; else echo "FAIL $1: expected '$2', got '$3'"; failures=$((failures + 1)); fi
}

module() { # <name> [dependency...]
  mkdir -p "$tmp/$1"
  {
    echo "<project><artifactId>$1</artifactId><dependencies>"
    for d in "${@:2}"; do echo "<dependency><groupId>ec.yawar</groupId><artifactId>$d</artifactId></dependency>"; done
    echo "</dependencies></project>"
  } > "$tmp/$1/pom.xml"
  echo "$1" > "$tmp/$1/file.txt"
}

cd "$tmp"
git init -q
git config user.email test@example.com
git config user.name test
git config commit.gpgsign false
printf '<project><modules>\n<module>a</module>\n<module>b</module>\n<module>c</module>\n<module>e2e</module>\n</modules></project>\n' > pom.xml
module a
module b
module c
module e2e a b
mkdir docs && echo docs > docs/README.md
git add -A && git commit -qm base
base=$(git rev-parse HEAD)

changes() { # <file...>: a commit on top of base that changes the files; prints the --maven list
  git checkout -q "$base"
  for f in "$@"; do echo changed >> "$f"; done
  git add -A && git commit -qm change
  "$script" --maven "$base" HEAD
}

eq "a module nobody depends on: only itself" "c" "$(changes c/file.txt)"
eq "a module the e2e tests depend on: the e2e module is named too" "a,e2e" "$(changes a/file.txt)"
eq "both dependencies of the e2e tests: named once" "a,b,e2e" "$(changes a/file.txt b/file.txt)"
eq "the e2e module alone: only itself" "e2e" "$(changes e2e/file.txt)"
eq "documentation only: nothing to build" "" "$(changes docs/README.md)"
eq "the root pom: everything" "ALL" "$(changes pom.xml)"

if [ "$failures" -gt 0 ]; then echo "$failures failed"; exit 1; fi
echo "all passed"
