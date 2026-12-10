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
| `production` | **@JuanGuevara90** approves | PR only from `qa` (the first promotion also takes `release/production-<1..7>`, see below), `professor-approval` check (his approval on the latest commit), QA report | Done |

Direct pushes, force pushes and deletion are blocked on the three branches.

## First promotion to production, in 8 parts

`production` is far behind `qa`, so the first promotion goes in 8 small PRs (about 65 files at most each) and one
tag, `v1.0.0`, at the end. Parts 1 to 7 come from `release/production-<n>`, part 8 is the normal PR `qa → production`.

| Part | Contents | Production runs |
|---|---|---|
| 1 | base: `.github`, `.mvn`, root files (`pom.xml`, `mvnw`, `Makefile`…), `docs`, `load-tests` | nothing, it only verifies |
| 2 | infra: `infra/`, `deploy/aws`, `deploy/local`, `deploy/kind` | Terraform only |
| 3 | `api-gateway` | nothing, it only verifies |
| 4 | `config-server`, `discovery-service`, `e2e-tests`, `deploy/n8n`, `deploy/ad` | nothing, it only verifies |
| 5 | `yawar-platform` | nothing, it only verifies |
| 6 | `deploy/helm`, `deploy/keycloak` | the platform services (config-server, discovery-service, api-gateway) from the verified qa image bundle; ms-donors and the web stay at 0 replicas |
| 7 | `ms-donors`, first half: `domain`, `application/port`, `infrastructure/persistence` and the Flyway migrations (with their tests; the persistence implements the ports, so the half compiles on its own) | nothing, it only verifies |
| 8 | everything else: `qa → production` (second half of `ms-donors` and any file not listed above) | the normal flow, then the tag and the Release |

The lists live in `.github/scripts/release-parts.sh` (`make release-parts` shows how many files each part still has).

- `make release-part PART=<1..7>` creates the local branch `release/production-<n>` from `origin/production`, brings
  the part's files with `git checkout origin/qa -- <paths>` and removes what qa removed. It stages, it does not commit
  or push: review, `git commit -S`, `git push -u origin release/production-<n>` and open the PR to `production`.
- `branch-guard` accepts that branch only if **every file that differs from `production` is identical to the one in
  `origin/qa`** and `origin/qa` has a successful `deploy` run (qa). It runs the script of `origin/qa`, and there is no
  label, input or variable to skip it.
- `ci` does not build the PR of a part: it checks out the `origin/qa` commit the parts were cut from (the one with a
  successful qa deployment), runs the tests of the modules of that part, and the required `ci` gate needs them to pass
  (`release-parts.sh test-jobs <n>`): 1 = the `test-*.sh` scripts, contracts, gitleaks and Trivy; 2 = Terraform;
  3 = api-gateway; 4 = config-server, discovery-service, `test_realm.py` (idp-mock) and `test_federation.py` (Samba AD);
  5 = yawar-platform; 6 = `helm template`, `test_realm.py` and `test_federation.py`; 7 = ms-donors (`-pl ms-donors -am`).
  Parts 3 to 7 also run `e2e` and `load (k6)` on the qa commit; in parts 1 and 2 they end green with "no aplica" (no job
  is skipped). The summary of the gate says
  `pruebas ejecutadas sobre qa <sha>, módulos de la parte <n>`. The push that merges a part into `production` tests
  nothing again. Part 8 (from `qa`) runs the whole `ci`.
- `deploy` (production) asks which PR brought the commit: parts 1, 3, 4, 5 and 7 only wait for `ci` and check that a qa
  run verified those files, with no environment approval and no secrets; part 2 applies Terraform and stops; part 6
  deploys the platform services with the images of that qa run; part 8 is the normal flow (the images of the qa run
  with the same files).
- `release` creates no tag or Release for parts 1 to 7. Part 8 gets `v1.0.0`; its notes list the 8 parts.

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
The `production-approval` workflow runs only on PRs targeting `production`:
it requests @JuanGuevara90's review and the required check `professor-approval`
passes only when he has approved the latest commit. PRs to `dev` and `qa` never notify him.
