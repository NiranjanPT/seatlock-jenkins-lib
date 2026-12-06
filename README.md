# seatlock-jenkins-lib

The Jenkins Shared Library behind SeatLock's CI pipeline
([github.com/NiranjanPT/seatlock](https://github.com/NiranjanPT/seatlock), `Jenkinsfile`). Jenkins knows it as
**`seatlock-lib`** (global library, configured as code in `seatlock/devtools/jenkins/casc/casc.yaml`).

```groovy
@Library('seatlock-lib@v1.1.0') _   // always a tag: a library change never reaches main unannounced
```

## Why a separate repository
- **Versioned on its own:** the app's Jenkinsfile pins a tag. A library change is released with a new tag and adopted
  with a one-line change in the app repo, which the app's own pipeline then tests.
- **Reusable:** any other repository can call the same steps.
- **Tested on its own** (`./mvnw test`, job `seatlock-jenkins-lib`), without running the whole app pipeline.

## Layout
| Path | What |
|---|---|
| `vars/*.groovy` | The pipeline steps (one file = one step, `call()`), small and documented at the top of each file. |
| `src/com/seatlock/ci/` | Pure Groovy helpers without Jenkins APIs (`@NonCPS`): version rules, Sonar keys, image tags, report parsing, Slack text. Unit-tested. |
| `test/groovy/` | JUnit 6 tests of `src/` and JenkinsPipelineUnit tests of `vars/` (mocked `sh`, `docker`, `env`, ...). |
| `pom.xml`, `mvnw` | Only for the tests: Groovy 2.4.21 (Jenkins' Pipeline Groovy), JenkinsPipelineUnit 1.31 (repo.jenkins-ci.org). |

## Steps
Every step wraps its body in `ciStep`, which records the stage's time and, on an error, the build's failing stage.

| Step | Stage | What it does |
|---|---|---|
| `seatlockConfig()` | - | Single source of truth: pinned images (Maven, Node, sonar-scanner, Trivy and yq by digest), network `seatlock-devtools`, cache volumes, registry `localhost:8092`, Jenkins IDs, the six images, the gitops repository (file, key, credential) and the prod approval (approvers, timeout). |
| `ciVersion()` | Checkout & version | `GIT_SHA`, `VERSION` (POM), and the rules (`VersionRules`): main = `-SNAPSHOT`, publishes `:<sha>` + `:main-latest`; tag `vX.Y.Z` = POM `X.Y.Z`, publishes `:<sha>` + `:X.Y.Z`; other branches publish nothing. |
| `ciPrepare()` | Checkout & version | Cache volumes (uid 1000) and `seatlock/minio:2025-10-15` built from `infra/minio` if missing. |
| `mavenRun(goals, opts)` | (helper) | The image's Maven 3.9.16 in `maven:3.9.16-eclipse-temurin-25` (a guard keeps it equal to the wrapper's version), on this node: Nexus mirror (managed settings.xml), the `seatlock-ci-m2` volume, the docker socket + `TESTCONTAINERS_HOST_OVERRIDE=host.docker.internal` for Testcontainers, Resolver file locks. |
| `mavenBuild()` | Backend unit tests | `mvn test` with JaCoCo. |
| `frontendBuild()` | Frontend | `npm ci`, lint, format:check, typecheck, Vitest + coverage, build, `npm audit --omit=dev --audit-level=critical`. |
| `mavenIntegrationTests()` | Backend integration tests | `mvn verify -DskipUTs`: the Testcontainers ITs; JaCoCo appends to the unit tests' data. |
| `sonarAnalysis(p)` + `qualityGate(p)` | Sonar backend / frontend | Analysis (backend: `compile` + the Maven scanner in one call, so the reactor module `common` resolves; frontend: sonar-scanner CLI), then the gate via the webhook; fails unless `OK`. Before waiting, the gate checks that the only `report-task.txt` in the workspace is this project's and logs the project key + analysis task id (the Sonar plugin takes the first file it finds). Non-main branches use throwaway keys. |
| `owaspScan()` | OWASP Dependency-Check | `update-only` with the NVD key (3 attempts, 60 s apart: the NVD client does not retry a Cloudflare 522), then `aggregate -DautoUpdate=false`; fails at CVSS >= 9 or when NVD stays down; HTML/XML/JSON reports. |
| `publishMaven()` | Publish Maven | `mvn deploy -DskipTests -DskipITs` to Nexus (tests already passed in the same build; Failsafe 3.6.x needs `-DskipITs`, it ignores `-DskipTests`). |
| `dockerBuildAll()` | Docker build | Five services from `docker/spring-service.Dockerfile` + the frontend, `:<sha>`, OCI labels. |
| `trivyScan()` | Trivy | Per image, **without the docker socket** (`docker save` → tarball): reports HIGH+CRITICAL, fails on **CRITICAL with a fix**. |
| `dockerPush()` | Push images | Login with `nexus-deploy` into a throwaway `DOCKER_CONFIG`, push all tags, record digests. |
| `gitopsBump()` | Deploy dev (gitops) | Main only: clones `seatlock-gitops` with `github-gitops-push` (token via `GIT_ASKPASS`, never in a URL or the log), sets `.global.image.tag` in `charts/seatlock/values-dev.yaml` to the sha with yq (the key must exist), commits `chore(dev): seatlock <sha>` and pushes; no commit if unchanged; a push rejected because main moved on is retried (fetch, reset, re-apply) up to 3 times. ArgoCD rolls the commit out. |
| `prodApproval()` | Prod approval (`agent none`) | Main only: `input` "Promote <sha> to prod?" inside `timeout(15 min)`, only the approvers may answer; the outcome (approved / rejected by whom / no answer) is recorded and sent to Slack, the build stays green; an aborted build stays aborted. **Until P16 it deploys nothing** (no prod environment yet); then "approved" bumps `values-aws.yaml`. |
| `ciReports()` | post | JUnit (backend/frontend counts), coverage (JaCoCo + Cobertura), Dependency-Check publisher, archives. |
| `buildSummary()` | post | `build-summary.md`: stage times, tests, coverage, gates, Dependency-Check (flagged "not trustworthy" if its stage failed), Trivy, images, the dev deployment (gitops commit). |
| `notifySlack()` | post | `#seatlock-ci` on failure, unstable and back-to-normal (any branch) and on success of main/tags; a `Deploy:` line links the gitops commit. |
| `dockerCleanup()` | post | Removes this build's local image tags **by exact name** (never a prune: the daemon is shared). |

## Rules the steps follow
- No secret in code: credentials only by ID (`nexus-deploy`, `nvd-api-key`, `sonar-token`, `slack-token`,
  `github-gitops-push`), used inside
  `withCredentials`/`configFileProvider`, never echoed.
- Never `docker system prune` / `buildx prune` / `volume prune`: Jenkins shares the laptop's Docker daemon.
- No `node {}` blocks: the build's CI stage holds one executor; parallel branches run on it, each step in its own
  container. `prodApproval` is the exception by design: it runs in a stage with `agent none`, so a waiting approval
  holds no executor.

## Develop
```bash
./mvnw test        # needs JDK 17+ and unzip; CI runs `mvn test` in maven:3.9.16-eclipse-temurin-21
```
Release: merge to `main`, tag `vX.Y.Z`, push the tag, bump `@Library('seatlock-lib@vX.Y.Z')` in the app's Jenkinsfile.

Dependency updates: Renovate (`renovate.json`) opens pull requests weekly, never automerged. The job
`seatlock-jenkins-lib` builds `main` only, so run a Renovate branch's tests by hand (`./mvnw test` on that branch, or
the CI command above) before merging.
