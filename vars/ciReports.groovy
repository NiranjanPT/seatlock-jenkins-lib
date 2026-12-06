/**
 * post/always: publishes what the build produced, whatever stage it reached. Every part is optional (a build that
 * failed early has fewer reports) and nothing here can fail the build.
 * - JUnit: backend (Surefire + Failsafe) and frontend (Vitest) separately, so the counts can be reported per side;
 * - coverage: JaCoCo (unit + IT) and the frontend's Cobertura report (Coverage plugin);
 * - Dependency-Check: its XML report into Jenkins' Dependency-Check view;
 * - archived: Dependency-Check HTML/XML/JSON, the Trivy reports.
 */
def call() {
    env.CI_TESTS_BACKEND = testsOf('backend', '**/target/surefire-reports/TEST-*.xml, **/target/failsafe-reports/TEST-*.xml')
    env.CI_TESTS_FRONTEND = testsOf('frontend', 'frontend/reports/junit.xml')

    quietly('backend coverage') {
        if (findFiles(glob: '**/target/site/jacoco/jacoco.xml')) {
            recordCoverage(id: 'backend-coverage', name: 'Backend coverage (JaCoCo, unit + IT)',
                           tools: [[parser: 'JACOCO', pattern: '**/target/site/jacoco/jacoco.xml']],
                           sourceCodeRetention: 'NEVER', skipPublishingChecks: true)
        }
    }
    quietly('frontend coverage') {
        if (fileExists('frontend/coverage/cobertura-coverage.xml')) {
            recordCoverage(id: 'frontend-coverage', name: 'Frontend coverage (Vitest)',
                           tools: [[parser: 'COBERTURA', pattern: 'frontend/coverage/cobertura-coverage.xml']],
                           sourceCodeRetention: 'NEVER', skipPublishingChecks: true)
        }
    }
    quietly('Dependency-Check') {
        if (fileExists('target/dependency-check-report.xml')) {
            dependencyCheckPublisher(pattern: 'target/dependency-check-report.xml')
        }
    }
    archiveArtifacts(allowEmptyArchive: true, fingerprint: false,
                     artifacts: 'target/dependency-check-report.*, reports/trivy/**')
}

/** "697 (0 failed, 0 skipped)", or '' when there are no reports */
private String testsOf(String side, String pattern) {
    String result = ''
    quietly("${side} tests") {
        def t = junit(allowEmptyResults: true, testResults: pattern)
        if (t.totalCount > 0) {
            result = "${t.totalCount} (${t.failCount} failed, ${t.skipCount} skipped)"
        }
    }
    return result
}

private void quietly(String what, Closure body) {
    try {
        body()
    } catch (err) {
        echo "ciReports: ${what} not published: ${err}"
    }
}
