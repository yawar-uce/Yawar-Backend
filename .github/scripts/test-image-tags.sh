#!/usr/bin/env bash
# Regression test of the image reuse of the monorepo deployment (YAW-224). changed-modules.sh --images ended with status 1
# when the last module (samba-ad) had not changed, and "! changed-modules.sh | grep -qx" in resolve-image-tags.sh (with
# pipefail) then marked every service "unchanged": qa kept running the images of 95feef6 (7 Dec) after #68-#88.
#   1. between 95feef6 and 4e1f818 (real history) ms-donors changed: the script exits 0, lists it, and resolve builds it;
#   2. in a throw-away repository where only api-gateway changed, resolve builds api-gateway and still reuses the others;
#   3. changed-modules.sh exits 0 whatever its answer, in the four modes; --coldchain answers true for a change in the
#      gateway and false for a docs-only commit.
# Needs the full history (fetch-depth 0). AWS is faked.
set -euo pipefail

root=$(cd "$(dirname "$0")/../.." && pwd)
scripts=$root/.github/scripts
tmp=$(mktemp -d)
trap 'rm -rf "$tmp"' EXIT
failures=0

eq() { # <name> <expected> <actual>
  if [ "$2" = "$3" ]; then echo "PASS $1"; else echo "FAIL $1: expected '$2', got '$3'"; failures=$((failures + 1)); fi
}
has() { # <name> <module> <list>: the module is a line of the list
  if grep -qx "$2" <<<"$3"; then echo "PASS $1"; else echo "FAIL $1: '$2' is not in: $(tr '\n' ' ' <<<"$3")"; failures=$((failures + 1)); fi
}
status() { # <command...>: its exit status, without stopping the test
  local code=0
  "$@" >/dev/null 2>&1 || code=$?
  echo "$code"
}

# aws: every tag lookup fails (the image of TAG is not in ECR); the newest image of every repository is $FAKE_NEWEST.
mkdir "$tmp/bin"
cat >"$tmp/bin/aws" <<'EOF'
#!/usr/bin/env bash
case "$*" in
  *--image-ids*) exit 254 ;;
  *) echo "$FAKE_NEWEST" ;;
esac
EOF
chmod +x "$tmp/bin/aws"
export PATH="$tmp/bin:$PATH" AWS_REGION=us-east-1
export GIT_CONFIG_GLOBAL=/dev/null GIT_CONFIG_SYSTEM=/dev/null

resolve() { # <tag> <newest> <out-file>: prints the modules to build; run from the repository to resolve
  TAG=$1 FAKE_NEWEST=$2 "$scripts/resolve-image-tags.sh" "$3"
}
tag_of() { awk -F'\t' -v m="$2" '$1 == m {print $2}' "$1"; }

# --- 1. the real case ---
old=$(git -C "$root" rev-parse 95feef68ae7abfaaf8de616e817ffad59fea4d8e)
new=$(git -C "$root" rev-parse 4e1f818)
cd "$root"
eq "changed-modules --images exits 0 (95feef6..4e1f818)" 0 "$(status "$scripts/changed-modules.sh" --images "$old" "$new")"
changed=$("$scripts/changed-modules.sh" --images "$old" "$new")
has "ms-donors changed between 95feef6 and 4e1f818" ms-donors "$changed"
to_build=$(resolve "$new" "$old" "$tmp/real.tsv" 2>/dev/null)
has "resolve builds ms-donors" ms-donors "$to_build"
eq "resolve gives ms-donors the new tag" "$new" "$(tag_of "$tmp/real.tsv" ms-donors)"
while read -r module; do
  [ -n "$module" ] || continue
  eq "resolve gives $module the new tag" "$new" "$(tag_of "$tmp/real.tsv" "$module")"
done <<<"$changed"

# --- 2. the reuse still works: only api-gateway changed ---
git init -q -b main "$tmp/repo"
cd "$tmp/repo"
export GIT_AUTHOR_NAME=test GIT_AUTHOR_EMAIL=t@example.com GIT_COMMITTER_NAME=test GIT_COMMITTER_EMAIL=t@example.com
mkdir -p api-gateway ms-donors deploy/ad docs
for m in api-gateway ms-donors; do echo '<project/>' >$m/pom.xml; echo 'FROM scratch' >$m/Dockerfile; done
echo 'FROM scratch' >deploy/ad/Dockerfile
echo '<project/>' >pom.xml
git add -A && git commit -qm first
first=$(git rev-parse HEAD)
echo changed >api-gateway/Gateway.java
git add -A && git commit -qm "only api-gateway"
second=$(git rev-parse HEAD)
eq "changed-modules --images exits 0 when samba-ad did not change" 0 "$(status "$scripts/changed-modules.sh" --images "$first" "$second")"
eq "changed-modules --images lists only api-gateway" "api-gateway" "$("$scripts/changed-modules.sh" --images "$first" "$second")"
to_build=$(resolve "$second" "$first" "$tmp/synthetic.tsv" 2>/dev/null)
eq "resolve builds only api-gateway" "api-gateway" "$to_build"
eq "api-gateway gets the new tag" "$second" "$(tag_of "$tmp/synthetic.tsv" api-gateway)"
eq "ms-donors is reused" "$first" "$(tag_of "$tmp/synthetic.tsv" ms-donors)"
eq "samba-ad is reused" "$first" "$(tag_of "$tmp/synthetic.tsv" samba-ad)"

echo docs >docs/readme.md
git add -A && git commit -qm "docs only"
third=$(git rev-parse HEAD)
to_build=$(resolve "$third" "$second" "$tmp/docs.tsv" 2>/dev/null)
eq "a docs-only commit builds nothing" "" "$to_build"
eq "and keeps the tag of api-gateway" "$second" "$(tag_of "$tmp/docs.tsv" api-gateway)"

# --- 3. a service switched off in the Helm chart has no image and no ECR repository (YAW-237) ---
mkdir -p ms-appointments deploy/helm/yawar
echo '<project/>' >ms-appointments/pom.xml
echo 'FROM scratch' >ms-appointments/Dockerfile
cat >deploy/helm/yawar/values.yaml <<'EOF'
ms-donors:
  image: { repository: yawar/ms-donors }
ms-appointments:
  image: { repository: yawar/ms-appointments }
  enabled: false
mailpit:
  enabled: false
EOF
git add -A && git commit -qm "ms-appointments, switched off"
fourth=$(git rev-parse HEAD)
listed=$("$scripts/build-images.sh" --list)
eq "a disabled service is not listed" "0" "$(grep -cx ms-appointments <<<"$listed" || true)"
has "the enabled services still are" ms-donors "$listed"
to_build=$(resolve "$fourth" "$third" "$tmp/off.tsv" 2>/dev/null)
eq "a disabled service is not built or published" "0" "$(grep -cx ms-appointments <<<"$to_build" || true)"
eq "and gets no tag, so no ECR lookup" "" "$(tag_of "$tmp/off.tsv" ms-appointments)"
sed -i '/^ms-appointments:/,/^mailpit:/{/enabled: false/d}' deploy/helm/yawar/values.yaml
has "removing the flag lists it again" ms-appointments "$("$scripts/build-images.sh" --list)"
git checkout -q -- deploy/helm/yawar/values.yaml
printf 'ms-appointments:            # on in qa only\n  enabled: true\n' >deploy/helm/yawar/values-qa.yaml
has "a service that qa turns on is listed" ms-appointments "$("$scripts/build-images.sh" --list)"
rm deploy/helm/yawar/values-qa.yaml

# --- 4. status 0 in every mode, with or without changes ---
for mode in --maven --images --stack --coldchain --tls-restore --directory-restore --brokers; do
  eq "changed-modules $mode exits 0 with no change" 0 "$(status "$scripts/changed-modules.sh" "$mode" "$third" "$third")"
  eq "changed-modules $mode exits 0 with changes" 0 "$(status "$scripts/changed-modules.sh" "$mode" "$first" "$second")"
done

eq "changed-modules --coldchain is true when api-gateway changed" true "$("$scripts/changed-modules.sh" --coldchain "$first" "$second")"
eq "changed-modules --coldchain is false for a docs-only commit" false "$("$scripts/changed-modules.sh" --coldchain "$second" "$third")"
eq "changed-modules --coldchain is true when the base is unknown" true "$("$scripts/changed-modules.sh" --coldchain "" "$third")"

# What --stack treats as shared, and the build files that define the targets of the job, start the cold-chain job too.
for f in pom.xml mvnw mvnw.cmd .mvn/wrapper/maven-wrapper.properties yawar-platform/Lib.java Makefile build.mk; do
  mkdir -p "$(dirname "$f")"
  echo "$f" >>"$f"
  git add -A && git commit -qm "touch $f"
  eq "changed-modules --coldchain is true when $f changed" true "$("$scripts/changed-modules.sh" --coldchain HEAD~1 HEAD)"
  eq "changed-modules --stack agrees for $f" true "$("$scripts/changed-modules.sh" --stack HEAD~1 HEAD)"
done
# A module the job does not exercise does not start it (the --stack answer is true there: it rebuilds every service).
echo more >>ms-donors/Other.java
git add -A && git commit -qm "only ms-donors"
eq "changed-modules --coldchain is false when only ms-donors changed" false "$("$scripts/changed-modules.sh" --coldchain HEAD~1 HEAD)"

# --- 5. the kind test of the restored TLS certificate (YAW-358) runs only when what it covers changed ---
tls() { "$scripts/changed-modules.sh" --tls-restore "$@"; }
within() { # <name> <text> <where>: the text is somewhere in it
  if grep -qF -- "$2" <<<"$3"; then echo "PASS $1"; else echo "FAIL $1: '$2' not found"; failures=$((failures + 1)); fi
}
for f in deploy/aws/node-lib.sh deploy/aws/node-db-restore.sh deploy/helm/yawar/templates/ingress.yaml \
  deploy/helm/yawar/values-qa.yaml deploy/kind/tls-restore-test.sh deploy/kind/kind.mk .github/scripts/db-backup.sh \
  .github/scripts/db-restore.sh .github/scripts/db-common.sh .github/scripts/test-db-backup.sh .github/scripts/retry.sh \
  infra/terraform/modules/yawar-k8s/main.tf; do
  mkdir -p "$(dirname "$f")"
  echo "$f" >>"$f"
  git add -A && git commit -qm "touch $f"
  eq "changed-modules --tls-restore is true when $f changed" true "$(tls HEAD~1 HEAD)"
done
for f in ms-donors/Another.java docs/DEPLOYMENT.md deploy/local/compose.yaml .github/scripts/aws-secrets.sh \
  .github/workflows/deploy.yml infra/terraform/envs/qa/main.tf; do
  mkdir -p "$(dirname "$f")"
  echo "$f" >>"$f"
  git add -A && git commit -qm "touch $f"
  eq "changed-modules --tls-restore is false when only $f changed" false "$(tls HEAD~1 HEAD)"
done
eq "changed-modules --tls-restore is true when the base is unknown" true "$(tls "" HEAD)"
eq "changed-modules --tls-restore looks at every commit of the change" true "$(tls HEAD~8 HEAD)"

# The workflows: ci.yml asks the filter (a pull request to qa runs it always), the promotion to production always runs it.
ci=$scripts/../workflows/ci.yml
lint_job=$(awk '/^  security:/{on=1} on&&/^  [a-z-]+:$/&&!/security:/{on=0} on' "$ci")
within "the lint job of ci.yml has its 15 minutes again" "timeout-minutes: 15" "$lint_job"
within "ci.yml asks the filter before the kind TLS test" 'changed-modules.sh --tls-restore "$BASE"' "$lint_job"
within "... and a pull request to qa runs it whatever changed" '[ "$BASE_REF" = qa ]' "$lint_job"
eq "... it is the only way ci.yml runs it" 1 "$(grep -c "make kind-tls-test" "$ci")"
within "... and says so when it does not run" "kind TLS test: not run" "$lint_job"
within "the promotion to production always runs it" "::make kind-tls-test" "$(cat "$scripts/../workflows/release-ci.yml")"

# --- 6. the test of the restored directory (YAW-359: real Samba AD and Keycloak) runs only when what it covers changed ---
directory() { "$scripts/changed-modules.sh" --directory-restore "$@"; }
for f in deploy/ad/seed-users.sh deploy/ad/backup-restore-test.sh deploy/aws/node-lib.sh deploy/aws/node-db-restore.sh \
  deploy/keycloak/import.sh deploy/keycloak/realms/yawar-dev.yaml deploy/local/compose.yaml \
  deploy/helm/yawar/templates/samba-ad.yaml deploy/helm/yawar/templates/keycloak.yaml .github/scripts/retry.sh; do
  mkdir -p "$(dirname "$f")"
  echo "$f" >>"$f"
  git add -A && git commit -qm "touch $f"
  eq "changed-modules --directory-restore is true when $f changed" true "$(directory HEAD~1 HEAD)"
done
for f in ms-donors/OneMore.java docs/DEPLOYMENT.md deploy/kind/kind.mk deploy/helm/yawar/values.yaml deploy/local/.env.example \
  .github/workflows/deploy.yml .github/scripts/db-backup.sh; do
  mkdir -p "$(dirname "$f")"
  echo "$f" >>"$f"
  git add -A && git commit -qm "touch $f"
  eq "changed-modules --directory-restore is false when only $f changed" false "$(directory HEAD~1 HEAD)"
done
eq "changed-modules --directory-restore is true when the base is unknown" true "$(directory "" HEAD)"

# ci.yml: a job of its own (the test takes minutes), which asks the filter; a pull request to qa runs it always.
directory_job=$(awk '/^  directory:/{on=1; print; next} on&&/^  [a-z-]+:$/{on=0} on' "$ci")
within "ci.yml has a job for the directory test" "name: directory backup" "$directory_job"
within "... which asks the filter" 'changed-modules.sh --directory-restore "$BASE"' "$directory_job"
within "... and a pull request to qa runs it whatever changed" '[ "$BASE_REF" = qa ]' "$directory_job"
within "... says so when it does not run" "directory test: not run" "$directory_job"
within "... and is never skipped as a job: its steps are" "RUN: \${{ needs.scope.outputs.release_part != 'true' }}" "$directory_job"
eq "... it is the only place where ci.yml runs it" 1 "$(grep -c "make ad-backup-test" "$ci")"
gate=$(awk '/^  ci:/{on=1; print; next} on&&/^  [a-z0-9-]+:$/{on=0} on' "$ci")
within "... and the gate of ci.yml requires it" 'for result in "$SECURITY" "$UNIT" "$FUNCTIONAL" "$DIRECTORY"' "$gate"
within "... reading its result" 'DIRECTORY: ${{ needs.directory.result }}' "$gate"

# --- 7. the drain test against real brokers (YAW-363) runs only when what it covers changed ---
brokers() { "$scripts/changed-modules.sh" --brokers "$@"; }
for f in deploy/aws/node-quiesce.sh deploy/aws/quiesce-brokers-test.sh deploy/aws/node-lib.sh deploy/local/compose.yaml; do
  mkdir -p "$(dirname "$f")"
  echo "$f" >>"$f"
  git add -A && git commit -qm "touch $f"
  eq "changed-modules --brokers is true when $f changed" true "$(brokers HEAD~1 HEAD)"
done
for f in ms-donors/OneMore.java deploy/aws/node-db-backup.sh deploy/helm/yawar/values.yaml .github/workflows/environment-down.yml; do
  mkdir -p "$(dirname "$f")"
  echo "$f" >>"$f"
  git add -A && git commit -qm "touch $f"
  eq "changed-modules --brokers is false when only $f changed" false "$(brokers HEAD~1 HEAD)"
done
eq "changed-modules --brokers is true when the base is unknown" true "$(brokers "" HEAD)"
within "ci.yml asks the filter before the drain test against real brokers" 'changed-modules.sh --brokers "$BASE"' "$(cat "$ci")"
eq "... and runs it in one place" 1 "$(grep -c "make quiesce-test" "$ci")"
eq "release-ci.yml runs it with the node scripts (the kind job)" 1 "$(grep -c "::make quiesce-test" "$scripts/../workflows/release-ci.yml")"

[ "$failures" -eq 0 ] || { echo "$failures check(s) failed"; exit 1; }
echo "Image reuse checks passed."
