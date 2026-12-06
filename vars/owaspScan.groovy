/**
 * Stage "OWASP Dependency-Check": one aggregate report for all Maven modules (HTML, XML, JSON in target/).
 * Fails at CVSS >= 9 (pom.xml); everything else is reported (Jenkins' Dependency-Check view + archived reports).
 * Runs in parallel with the SonarQube stage (neither writes the same files).
 *
 * Two Maven calls, so a flaky NVD cannot produce a report from half a database:
 * 1. `update-only`: refreshes the NVD data in its own volume (the first run downloads all ~440k CVEs, minutes with the
 *    API key; later runs fetch only the changes). Up to 3 attempts, a minute apart. Why: the NVD client retries only
 *    HTTP 429/502/503/504; build #3 died at 86 % of the first download on a Cloudflare 522, and a failed update keeps
 *    no progress (the "last modified" marker is saved only on success), so the next run starts over.
 * 2. `aggregate -DautoUpdate=false`: the analysis, against the database step 1 just completed.
 * If NVD is still failing after 3 attempts, the stage fails: no silent scan against stale or partial data.
 * env.CI_DEPCHECK = 'ok' only after both calls succeeded; buildSummary uses it to flag an untrustworthy report.
 */
def call() {
    ciStep {
        def cfg = seatlockConfig()
        String data = '-DdataDirectory=/cache/dependency-check'
        Map opts = [mavenOpts : '-Xmx1g',
                    dockerArgs: ["-v ${cfg.volumes.dependencyCheck}:/cache/dependency-check"]]
        withCredentials([string(credentialsId: cfg.credentials.nvd, variable: 'NVD_API_KEY')]) {
            int attempt = 0
            retry(3) {
                if (attempt++ > 0) {
                    echo "Dependency-Check: NVD update failed, attempt ${attempt} of 3 in 60 s"
                    sleep(time: 60, unit: 'SECONDS')
                }
                mavenRun("org.owasp:dependency-check-maven:update-only ${data}",
                         opts + [label: "OWASP Dependency-Check: NVD update (attempt ${attempt})"])
            }
            mavenRun("org.owasp:dependency-check-maven:aggregate ${data} -DautoUpdate=false",
                     opts + [label: 'OWASP Dependency-Check: analysis (aggregate)'])
        }
        env.CI_DEPCHECK = 'ok'
    }
}
