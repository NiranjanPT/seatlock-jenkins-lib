import com.seatlock.ci.Downloads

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
 * If NVD is still failing after 3 attempts: P16 fallback, as for Trivy. After every successful update the step writes the
 * time into a marker in the data volume (.seatlock-updated-at). A failed update keeps the database of the last
 * successful one (at most with some newer records on top; its "last modified" point is saved only on success), so the
 * analysis may run against it when the marker is younger than 48 h: with a warning in the summary and Slack. No marker or an older one: the stage fails, no scan on
 * stale data. A first-ever download that fails has no marker, so it still fails, exactly as before.
 * env.CI_DEPCHECK = 'ok' only after both calls succeeded; buildSummary uses it to flag an untrustworthy report.
 */
def call() {
    ciStep {
        def cfg = seatlockConfig()
        String data = '-DdataDirectory=/cache/dependency-check'
        Map opts = [mavenOpts : '-Xmx1g',
                    dockerArgs: ["-v ${cfg.volumes.dependencyCheck}:/cache/dependency-check"]]
        String volume = "-v ${cfg.volumes.dependencyCheck}:/cache/dependency-check"
        String marker = '/cache/dependency-check/.seatlock-updated-at'
        withCredentials([string(credentialsId: cfg.credentials.nvd, variable: 'NVD_API_KEY')]) {
            int attempt = 0
            try {
                retry(3) {
                    if (attempt++ > 0) {
                        echo "Dependency-Check: NVD update failed, attempt ${attempt} of 3 in 60 s"
                        sleep(time: 60, unit: 'SECONDS')
                    }
                    mavenRun("org.owasp:dependency-check-maven:update-only ${data}",
                             opts + [label: "OWASP Dependency-Check: NVD update (attempt ${attempt})"])
                }
                sh label: 'Dependency-Check: record the successful update', script:
                    "docker run --rm ${volume} --entrypoint sh ${cfg.images.maven} -c 'date +%s > ${marker}'"
            } catch (err) {
                if (Downloads.isBuildAbort(err)) {
                    throw err
                }
                String updatedAt = sh(label: 'Dependency-Check: last successful update', returnStdout: true, script:
                    "docker run --rm ${volume} --entrypoint sh ${cfg.images.maven} -c 'cat ${marker} 2>/dev/null || true'")
                Map decision = Downloads.fallback('NVD data (Dependency-Check)',
                                                  Downloads.ageHoursFromEpochSeconds(updatedAt, System.currentTimeMillis()))
                if (!decision.usable) {
                    error(decision.error as String)
                }
                ciWarn(decision.warning as String)
            }
            mavenRun("org.owasp:dependency-check-maven:aggregate ${data} -DautoUpdate=false",
                     opts + [label: 'OWASP Dependency-Check: analysis (aggregate)'])
        }
        env.CI_DEPCHECK = 'ok'
    }
}
