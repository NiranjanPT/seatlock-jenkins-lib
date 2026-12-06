/**
 * Stage "OWASP Dependency-Check": one aggregate report for all Maven modules (HTML, XML, JSON in target/).
 * Fails at CVSS >= 9 (pom.xml); everything else is reported (Jenkins' Dependency-Check view + archived reports).
 * The NVD data lives in its own volume: the first run downloads the whole NVD (minutes, with the API key), later
 * runs only fetch the changes. Runs in parallel with the SonarQube stage (neither compiles nor writes the same files).
 */
def call() {
    ciStep {
        def cfg = seatlockConfig()
        withCredentials([string(credentialsId: cfg.credentials.nvd, variable: 'NVD_API_KEY')]) {
            mavenRun('org.owasp:dependency-check-maven:aggregate -DdataDirectory=/cache/dependency-check',
                     [label     : 'OWASP Dependency-Check (aggregate)',
                      mavenOpts : '-Xmx1g',
                      dockerArgs: ["-v ${cfg.volumes.dependencyCheck}:/cache/dependency-check"]])
        }
    }
}
