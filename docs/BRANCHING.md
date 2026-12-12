# Branching, versioning and Jira integration

## Flow

```
feature/YAW-xx-name ──PR──▶ dev ──PR──▶ qa ──PR──▶ production
   (from dev)            (In DEV)    (QA)        (Done, approved by professor)
```

| Branch | Who merges | Requirements | Jira status after deploy |
|---|---|---|---|
| `dev` | team | PR, `ci` + `branch-guard` green, Jira key and commit/PR format (see below) | In DEV |
| `qa` | team | PR only from `dev`, `ci` + `branch-guard` green | QA |
| `production` | **@JuanGuevara90** approves | PR only from `qa` (the first promotion also takes `release/production-<n>`, see below), his approval on the latest commit (blocked by the branch ruleset in GitHub, not by a CI check), QA report | Done |

Direct pushes, force pushes and deletion are blocked on the three branches.

## First promotion to production, in parts of 40 to 50 files

`production` is far behind `qa`, so the first promotion goes in several PRs of 40 to 50 files each (never more than 50),
sent **one at a time**: the next one is opened only when the previous one is merged. There is one tag, `v1.0.0`, and
one GitHub Release, both on the last part. Every part but the last comes from `release/production-<n>`; the last one is
the normal PR `qa → production` with what is left.

The parts are not fixed lists: the files that differ between `origin/production` and `origin/qa` are put in this order
and cut in parts of about the same size (planned up to 48 files, so that a small fix in qa does not push a part over 50):

| Order | Group | Files |
|---|---|---|
| 1 | CI: workflows and scripts | `.github/` |
| 2 | root Maven, docs, load-tests, local and kind | root files, `.mvn/`, `docs/`, `load-tests/`, `deploy/local/`, `deploy/kind/` |
| 3 | Terraform | `infra/` (all of it in one part, with nothing of other groups) |
| 4 | api-gateway | `api-gateway/` |
| 5 | config-server, discovery-service and e2e-tests | their folders |
| 6 | n8n and AD | `deploy/n8n/`, `deploy/ad/` |
| 7 | yawar-platform | `yawar-platform/` |
| 8 | AWS scripts, Helm and Keycloak | `deploy/aws/` (what runs on the node), `deploy/helm/`, `deploy/keycloak/` |
| 9 | ms-donors | `ms-donors/` |
| 10 | anything else | the rest |

A part can hold the end of one group and the start of the next. The last part is whatever is left in `qa`, also at
most 50 files; when ms-donors needs more room, the plan simply has one more part of ms-donors before it.
The groups live in `.github/scripts/release-parts.sh`. `make release-parts` lists the parts that are still to send,
with their number of files, what each one deploys and its contents:

```
part   files  deploys   contents
2 of 10     40  verifies  CI + root Maven, docs, load-tests, local and kind
...
3 of 10     44  terraform CI + root Maven, docs, load-tests, local and kind + Terraform
...
8 of 10     47  platform  AWS scripts, Helm and Keycloak + ms-donors
10 of 10    44  full + tag ms-donors
```

Part numbers go on from the parts already in production (a commit `🚀 release(production): part <n> of <N> — …` or a
merged `release/production-<n>`), so the plan is recomputed from what production still lacks.

**Every part declares what production does with it:**

| Deploys | When | Production runs |
|---|---|---|
| verifies | most parts | nothing: it waits for `ci` and checks that a qa run verified those files (no environment approval, no secrets) |
| `terraform` | the part that carries the **last file** of the Terraform group | Terraform only (needs the lab of account B and the credentials) |
| `platform` | the part that carries the **last file** of the AWS scripts, Helm and Keycloak group | the platform services (config-server, discovery-service, api-gateway) from the verified qa image bundle; ms-donors and the web stay at 0 replicas |
| `full` + tag | the last part, from `qa` | the normal flow, then the tag `v1.0.0` and the Release |

The decision is taken from the files of the part's pull request, not from its number: the group has to be complete in
the merged commit (identical to `qa`). A part that completes both applies Terraform as part of the platform deployment.

- `make release-part PART=<n>` creates the local branch `release/production-<n>` from `origin/production`, brings the
  part's files with `git checkout origin/qa -- <file>` and removes what qa removed. It stages, it does not commit or
  push: review, `git commit -S -m "$(.github/scripts/release-parts.sh title <n>)"`,
  `git push -u origin release/production-<n>` and open the PR to `production`. The last part is not a branch.
- `branch-guard` accepts that branch only if **at most 50 files differ from `production`, every one is identical to
  the one in `origin/qa`** and `origin/qa` has a successful `deploy` run (qa). It runs the script of `origin/qa`, and
  there is no label, input or variable to skip it. The PR `qa → production` must also have at most 50 files while
  there is no version tag.
- The PR of a part is tested by `release-ci.yml` (`ci.yml` handles dev, qa and pushes). It checks out the `origin/qa` commit
  the parts were cut from (the one with a successful qa deployment) and runs **only the tests of the code the part
  carries**, chosen by its files and not by its number (`release-parts.sh test-plan`), never the suite of other modules:

  | Files of the part | Jobs it gets |
  |---|---|
  | `.github/` | `unit` (`check-executable-scripts`, `test-blood-key`, `test-image-tags`, `test-platform-release`, `test-require-tests`) and `functional` (`test-db-backup` with a real PostgreSQL, `test-build-cache`, `test-release-parts`) |
  | a Java module (`yawar-platform`, `config-server`, `discovery-service`, `api-gateway`, `ms-donors`) | `unit` and `functional` of **that module** (`-pl`; what it depends on is built without running its tests) |
  | `docs/openapi`, `docs/asyncapi` | `contracts` (lint of every file) |
  | `infra/terraform` | `terraform` (fmt, validate and `terraform test` of every folder, the Lambda test); no e2e, no load |
  | `deploy/local`, `deploy/kind` | `local stack` (compose file, PostgreSQL, RabbitMQ and Redis healthy), `kind` (cluster, namespaces, registry) |
  | `api-gateway`, `config-server`, `discovery-service`, `ms-donors`, `e2e-tests` | `e2e` (the suite through the gateway, on the stack built from qa) |
  | `api-gateway`, `ms-donors`, `load-tests` | `load (k6)` (profile `gate`, up to 50 users, p95 <= 2 s) |
  | `deploy/n8n` | `n8n` (owner login rules, a real n8n healthy with its workflow, `check.mjs`) |
  | `deploy/ad` | `ad` (seed, simple bind of the 10 users over LDAPS, federation with Samba AD) |
  | `deploy/helm` | `helm` (lint, templates with the qa, production and kind values, platform deployment arguments) |
  | `deploy/keycloak` | `keycloak` (`test_realm.py` with idp-mock, `test_federation.py` with Samba AD) |

  The matrix of the workflow lists only the jobs that apply, so a job that does not apply to a part **is not created**.
  `yawar-platform` is a library, so it never gets `e2e` or `load`. A module bigger than a part (`api-gateway`,
  `yawar-platform`, `ms-donors`) is split, and then every part that carries a piece of it runs the tests of the whole
  module; the cuts fall between modules whenever one is close to the even cut (`infra/terraform` and `deploy/helm` do not fit
  next to what comes before them and are split too). Every job publishes its check `<job> results` with its totals (k6
  turns each threshold into a test case with the value it measured; the others are one test case per check).
  **A test job is never green without tests**: a part whose files have no tests gets the job `no tests apply`, which
  fails, and `require-tests.sh` fails any job whose reports are missing, empty or all skipped. The required `ci` gate
  needs every job of the part to pass. The PR description of each part has a `Test evidence` table
  (`release-parts.sh evidence <pr> <sha>`): ran N tests, or `not applicable: <reason>`. The push that merges a part into
  `production` tests nothing again. The last part (from `qa`) is tested the same way, by its files.
- When `qa` changes after a part was cut (a fix), `make release-update PART=<n>` on `release/production-<n>` stages what
  makes it the part <n> of the new plan; commit and push it (one more commit, no force-push) and the same PR follows `qa`.
- `release` creates no tag or Release for the parts. The last part gets `v1.0.0`; its notes list the parts.
- Tests: `.github/scripts/test-release-parts.sh` (plan, cuts, tests chosen by content, guard, deployment mode, notes) and `test-require-tests.sh` (a job without tests fails).

## Commit and PR format

Gitmoji + Conventional Commits, with the Jira key at the end (it links the commit to Jira).
PRs are merged with **Rebase and merge**, so every commit lands in `dev` as written.

```
<emoji> <type>(<scope>): <subject> (YAW-<n>)

[optional body: what and why, wrapped at 72 chars]

[optional footer: Refs: YAW-<n> | BREAKING CHANGE: <description>]
```

- English, imperative mood, lowercase subject, no final period, header ≤ 72 characters (`branch-guard` fails a longer one on PRs to `dev`).
- One logical change per commit; subtasks may be separate commits, each with its own key.
- No `Co-Authored-By`, "Generated with…" lines or tool attribution.

| Emoji | Type | Use for |
|---|---|---|
| ✨ | `feat` | new feature or endpoint |
| 🐛 | `fix` | bug fix |
| 🔒️ | `fix` | security fix (scope stays the component) |
| 📝 | `docs` | documentation, README, ADR, CHANGELOG |
| 🎨 | `style` | formatting only, no logic change |
| ♻️ | `refactor` | code change without behaviour change |
| ⚡️ | `perf` | performance |
| ✅ | `test` | add or fix tests |
| 🏗️ | `build` | build system, Maven/npm, Dockerfile |
| 👷 | `ci` | GitHub Actions, CI scripts |
| 🔧 | `chore` | config files, Makefile, tooling |
| 🗃️ | `feat` / `fix` | database migrations (Flyway) |
| 🧱 | `build` | infrastructure as code (Terraform, Helm, kind, compose) |
| ⬆️ | `build` | dependency upgrade |
| ⏪️ | `revert` | revert a previous commit |
| 🚀 | `release` | promotion PRs and version tags only |

Scopes — Backend: `ms-donors`, `platform`, `gateway`, `keycloak`, `ad`, `compose`, `kind`, `helm`,
`terraform`, `ci`, `docs`, `deps`, `qa`. Frontend: `web`, `auth`, `ui`, `api-client`, `ci`, `docs`,
`deps`, `qa`.

Examples:
```
✨ feat(ms-donors): add GET /donors/me with lazy profile creation (YAW-157)
🧱 build(compose): add postgres, rabbitmq, keycloak and mailpit (YAW-11)
👷 ci(ci): add jacoco coverage gate at 70% (YAW-79)
🔒️ fix(gateway): reject tokens without audience claim (YAW-33)
📝 docs(docs): document local environment startup (YAW-65)
```

**Branches:** `<type>/YAW-<n>-<short-kebab-slug>`, type ∈ `feature | fix | chore | docs | ci | build | test`
(e.g. `feature/YAW-36-ms-donors-skeleton`, `chore/YAW-11-local-environment`).

**Pull requests:** one Jira task per PR, base `dev`. The title uses the commit header format for the
whole task (e.g. `🧱 build(compose): local environment with docker compose (YAW-11)`) and the body
follows `.github/pull_request_template.md`. Promotion PRs: `🚀 release(qa): promote dev to qa — <YYYY-MM-DD>`
and `🚀 release(production): promote qa to production — <version tag>`.

**Enforcement:** on PRs to `dev`, `branch-guard` checks the PR title and every commit header
(`git log --no-merges --format=%s origin/dev..HEAD`) against:
```
^(✨|🐛|🔒️|📝|🎨|♻️|⚡️|✅|🏗️|👷|🔧|🗃️|🧱|⬆️|⏪️|🚀) (feat|fix|docs|style|refactor|perf|test|build|ci|chore|revert|release)(\([a-z0-9-]+\))?!?: .+ \(YAW-[0-9]+(, YAW-[0-9]+)*\)$
```
Several emojis carry an invisible variation selector (U+FE0F): copy them from the table above.
Promotion PRs to `qa`/`production` skip this check. To fix a failing commit, reword it on the feature
branch and push with `--force-with-lease`.

## Versions and tags (SemVer, per microservice)
- qa release candidate: `ms-donors-v0.1.0-rc.1`
- production release: `ms-donors-v0.1.0`
- Docker images in ECR are tagged with the commit SHA (immutable); the release tag points to that SHA.

## Jira automation
| Event in GitHub | Jira transition |
|---|---|
| Branch created with key | → In Progress |
| PR to `dev` opened | → In Review |
| Deployment to `dev` succeeded | → In DEV |
| Deployment to `qa` succeeded | → QA |
| Deployment to `production` succeeded | → Done |
| Build failed | → Build Broken (+ comment) |
| Build fixed | → In Review |

Requires the **GitHub for Jira** app and GitHub environments named `dev`, `qa`, `production`.

## Professor approval (qa → production only)
The `production-approval` workflow runs only on PRs targeting `production`: it requests @JuanGuevara90's review.
The approval is not a check of `ci`: the `production` ruleset of GitHub (`.github/rulesets/production.json`) requires
1 approving review of the latest push and dismisses stale reviews, so the PR cannot be merged until he approves, and every
other check stays green. PRs to `dev` and `qa` never notify him.
