# seatlock-jenkins-lib

The Jenkins Shared Library behind SeatLock's CI pipeline
([github.com/NiranjanPT/seatlock](https://github.com/NiranjanPT/seatlock), `Jenkinsfile`). Jenkins knows it as
**`seatlock-lib`** (global library, configured as code in `seatlock/devtools/jenkins/casc/casc.yaml`).

```groovy
@Library('seatlock-lib@v1.2.2') _   // always a tag: a library change never reaches main unannounced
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
| `seatlockConfig()` | - | Single source of truth: pinned images (Maven, Node, sonar-scanner, Trivy and yq by digest), network `seatlock-devtools`, cache volumes, registry `localhost:8092`, **ECR** (registry, region, AWS credential IDs, `prod-` tag prefix), Jenkins IDs, the six images, the gitops repository (values file per environment, key, credential) and the prod approval (approvers, timeout). |
| `ciVersion()` | Checkout & version | `GIT_SHA`, `VERSION` (POM), and the rules (`VersionRules`): main = `-SNAPSHOT`, publishes `:<sha>` + `:main-latest`; tag `vX.Y.Z` = POM `X.Y.Z`, publishes `:<sha>` + `:X.Y.Z`; other branches publish nothing. |
| `ciPrepare()` | Checkout & version | Cache volumes (uid 1000) and `seatlock/minio:2025-10-15` built from `infra/minio` if missing. |
| `mavenRun(goals, opts)` | (helper) | The image's Maven 3.9.16 in `maven:3.9.16-eclipse-temurin-25` (a guard keeps it equal to the wrapper's version), on this node: Nexus mirror (managed settings.xml), the `seatlock-ci-m2` volume, the docker socket + `TESTCONTAINERS_HOST_OVERRIDE=host.docker.internal` for Testcontainers, Resolver file locks. |
| `mavenBuild()` | Backend unit tests | `mvn test` with JaCoCo. |
| `frontendBuild()` | Frontend | `npm ci` (4 fetch retries, 20–120 s), lint, format:check, typecheck, Vitest + coverage, build, `npm audit --omit=dev --audit-level=critical`. |
| `mavenIntegrationTests()` | Backend integration tests | `mvn verify -DskipUTs`: the Testcontainers ITs; JaCoCo appends to the unit tests' data. |
| `sonarAnalysis(p)` + `qualityGate(p)` | Sonar backend / frontend | Analysis (backend: `compile` + the Maven scanner in one call, so the reactor module `common` resolves; frontend: sonar-scanner CLI), then the gate via the webhook; fails unless `OK`. Before waiting, the gate checks that the only `report-task.txt` in the workspace is this project's and logs the project key + analysis task id (the Sonar plugin takes the first file it finds). Non-main branches use throwaway keys. |
| `owaspScan()` | OWASP Dependency-Check | `update-only` with the NVD key (3 attempts, 60 s apart: the NVD client does not retry a Cloudflare 522); a success writes a time marker into the data volume. Then `aggregate -DautoUpdate=false`; fails at CVSS >= 9. If NVD stays down: the last complete database is used when the marker is < 48 h old (**warning** in summary + Slack), otherwise the stage fails. HTML/XML/JSON reports. |
| `publishMaven()` | Publish Maven | `mvn deploy -DskipTests -DskipITs` to Nexus (tests already passed in the same build; Failsafe 3.6.x needs `-DskipITs`, it ignores `-DskipTests`). |
| `dockerBuildAll()` | Docker build | Five services from `docker/spring-service.Dockerfile` + the frontend, `:<sha>`, OCI labels. A build that failed **on the network** (base-image pull, registry 5xx, rate limit: `Downloads.isNetworkError`) is tried once more; a compile error is not. |
| `trivyScan()` | Trivy | Per image, **without the docker socket** (`docker save` → tarball): reports HIGH+CRITICAL, fails on **CRITICAL with a fix**. DB download: 2 attempts × 10 min; if both fail, the cached DBs are used when both are < 48 h old (`DownloadedAt`, **warning** in summary + Slack), otherwise the stage fails. |
| `dockerPush()` / `dockerPush(registry: 'ecr')` | Push images | Login into a throwaway `DOCKER_CONFIG` (Nexus: `nexus-deploy`; ECR: `aws ecr get-login-password` with the Secret-text keys `aws-access-key-id` / `aws-secret-access-key`), push all tags strictly one after another (5 attempts each, pauses 15/30/60/120 s), log per layer what was already present, mounted from a sibling repository (ECR blob mounting) or uploaded, record digests. ECR gets the same images re-tagged (`CI_PUSHED_ECR`). |
| `gitopsBump()` / `gitopsBump(environment: 'prod')` | Deploy dev (gitops) / prodApproval | Main only: clones `seatlock-gitops` with `github-gitops-push` (token via `GIT_ASKPASS`, never in a URL or the log), sets `.global.image.tag` in the environment's values file (`values-dev.yaml`, `values-aws.yaml`) to the sha with yq (the key must exist), commits `chore(<env>): seatlock <sha>` and pushes; no commit if unchanged; a push rejected because main moved on is retried (fetch, reset, re-apply) up to 3 times. ArgoCD rolls the commit out. |
| `prodApproval()` | Prod approval (`agent none`) | Main only: `input` "Promote <sha> to prod?" inside `timeout(15 min)`, only the approvers may answer; the outcome (approved / rejected by whom / no answer) is recorded and sent to Slack, the build stays green; an aborted build stays aborted. **"Approved" deploys** (since P16), on an executor taken only then: `ecrPromote()` + `gitopsBump(environment: 'prod')`. Git only: a stopped EC2 instance does not fail the build, ArgoCD syncs when it starts. A failure after an approval fails the build and says so in Slack. |
| `ecrPromote()` | (prodApproval) | Adds `prod-<sha>` to the six images in ECR by re-putting the manifest (no layer transfer, same digest). Marks what was promoted, and the ECR lifecycle keeps the last 5 `prod-*` images however many unapproved builds follow. |
| `ciWarn(msg)` | (helper) | A warning that does not fail the build (e.g. a scan against a cached DB): `CI_WARNINGS`, shown in the summary and Slack. |
| `ciReports()` | post | JUnit (backend/frontend counts), coverage (JaCoCo + Cobertura), Dependency-Check publisher, archives. |
| `buildSummary()` | post | `build-summary.md`: stage times, tests, coverage, gates, Dependency-Check (flagged "not trustworthy" if its stage failed), Trivy, warnings, images (Nexus + ECR), the dev deployment (gitops commit). |
| `notifySlack()` | post | `#seatlock-ci` on failure, unstable and back-to-normal (any branch) and on success of main/tags; a `Deploy:` line links the gitops commit, a `:warning:` line lists the warnings. |
| `dockerCleanup()` | post | Removes this build's local image tags (Nexus and ECR names) **by exact name** (never a prune: the daemon is shared). The ECR names come from the config, so a failed or aborted ECR push leaves none behind. |

## Rules the steps follow
- No secret in code: credentials only by ID (`nexus-deploy`, `nvd-api-key`, `sonar-token`, `slack-token`,
  `github-gitops-push`, `aws-access-key-id`/`aws-secret-access-key` of IAM user `jenkins-ci`, ECR push only), used inside
  `withCredentials`/`configFileProvider`, never echoed.
- Never `docker system prune` / `buildx prune` / `volume prune`: Jenkins shares the laptop's Docker daemon.
- No `node {}` blocks: the build's CI stage holds one executor; parallel branches run on it, each step in its own
  container. `prodApproval` is the exception by design: it runs in a stage with `agent none`, so a waiting approval
  holds no executor, and takes one (`node {}`) only after "approved", for the deploy.
- External downloads never fail a build silently or needlessly: retries with timeouts, and for the vulnerability
  databases a cached copy only when it is < 48 h old, with a warning (`com.seatlock.ci.Downloads`).

## Develop
```bash
./mvnw test        # needs JDK 17+ and unzip; CI runs `mvn test` in maven:3.9.16-eclipse-temurin-21
```
Release: merge to `main`, tag `vX.Y.Z`, push the tag, bump `@Library('seatlock-lib@vX.Y.Z')` in the app's Jenkinsfile.

Dependency updates: Renovate (`renovate.json`) opens pull requests weekly, never automerged. The job
`seatlock-jenkins-lib` builds `main` only, so run a Renovate branch's tests by hand (`./mvnw test` on that branch, or
the CI command above) before merging.
