import com.seatlock.ci.CoverageMath
import com.seatlock.ci.DependencyCheckSummary
import com.seatlock.ci.StageTimes

/**
 * post/always (after ciReports): build-summary.md, archived with the build and printed in the log. Stage times (from
 * ciStep), test counts, coverage, quality gates, Dependency-Check and Trivy counts, the images with their digests.
 * Also sets env.CI_COVERAGE for Slack. Never fails the build.
 */
def call() {
    try {
        String coverage = coverageLine()
        env.CI_COVERAGE = coverage
        StringBuilder md = new StringBuilder()
        md << "# SeatLock build #${env.BUILD_NUMBER}: ${currentBuild.currentResult}\n\n"
        md << "| | |\n|---|---|\n"
        md << "| Branch | `${env.BRANCH_NAME}` (${env.CI_KIND ?: '?'} build) |\n"
        md << "| Commit / version | `${env.GIT_SHA ?: '?'}` / ${env.VERSION ?: '?'} |\n"
        md << "| Duration | ${currentBuild.durationString.replace(' and counting', '')} |\n"
        md << "| Failing stage | ${env.CI_FAILED_STAGE ?: '-'} |\n"
        md << "| Build | ${env.BUILD_URL} |\n\n"

        md << "## Stages\n\n| Stage | Time |\n|---|---|\n"
        for (Map s : StageTimes.fromEnv(env.getEnvironment())) {
            md << "| ${s.name} | ${StageTimes.format(s.millis)} |\n"
        }

        md << "\n## Tests\n\n- Backend (unit + IT): ${env.CI_TESTS_BACKEND ?: 'not run'}\n"
        md << "- Frontend (Vitest): ${env.CI_TESTS_FRONTEND ?: 'not run'}\n"
        md << "\n## Coverage (lines)\n\n${coverage ?: 'not measured'}\n"
        md << "\n## SonarQube quality gates\n\n"
        md << "- backend (`${env.SONAR_KEY_BACKEND ?: '-'}`): ${env.SONAR_GATE_BACKEND ?: 'not reached'}\n"
        md << "- frontend (`${env.SONAR_KEY_FRONTEND ?: '-'}`): ${env.SONAR_GATE_FRONTEND ?: 'not reached'}\n"
        md << "\n## OWASP Dependency-Check\n\n${dependencyCheckLine()}\n"
        md << "\n## Trivy (HIGH and CRITICAL per image; the gate fails on fixable CRITICAL)\n\n${env.CI_TRIVY ?: 'not run'}\n"
        if (env.CI_WARNINGS) {
            // Things that did not fail the build but must not go unnoticed (e.g. a scan against a cached database)
            md << "\n## Warnings\n\n"
            for (String w : env.CI_WARNINGS.split('\n')) {
                md << "- ${w}\n"
            }
        }
        md << "\n## Images\n\n"
        if (env.CI_PUSHED) {
            for (String list : [env.CI_PUSHED, env.CI_PUSHED_ECR]) {
                for (String ref : (list ?: '').split(',')) {
                    if (ref) {
                        md << "- pushed `${ref}`\n"
                    }
                }
            }
            for (String list : [env.CI_DIGESTS, env.CI_DIGESTS_ECR]) {
                for (String d : (list ?: '').split(',')) {
                    if (d) {
                        md << "- digest `${d}`\n"
                    }
                }
            }
        } else {
            md << "${env.CI_IMAGES ? 'built and scanned, not pushed (' + env.CI_KIND + ' build)' : 'not built'}\n"
        }
        md << "\n## Deploy\n\n- dev (gitops): ${env.CI_GITOPS ?: 'not deployed (' + (env.CI_KIND ?: '?') + ' build or an earlier stage failed)'}\n"
        // The prod approval comes after this summary (its own stage): its result is in the build description and Slack
        md << "- prod: after the manual approval (stage \"Prod approval\", main only)\n"
        writeFile file: 'build-summary.md', text: md.toString()
        archiveArtifacts artifacts: 'build-summary.md', allowEmptyArchive: true
        echo md.toString()
    } catch (err) {
        echo "buildSummary failed (the build result is not affected): ${err}"
    }
}

private String coverageLine() {
    List<String> parts = []
    def jacoco = findFiles(glob: '**/target/site/jacoco/jacoco.xml')
    if (jacoco) {
        List<String> xmls = []
        for (def f : jacoco) {
            xmls << readFile(f.path)
        }
        parts << "backend ${CoverageMath.jacocoPercent(xmls)} % (JaCoCo, unit + IT)"
    }
    if (fileExists('frontend/coverage/cobertura-coverage.xml')) {
        parts << "frontend ${CoverageMath.coberturaPercent(readFile('frontend/coverage/cobertura-coverage.xml'))} % (Vitest)"
    }
    return parts.join(' · ')
}

private String dependencyCheckLine() {
    if (!fileExists('target/dependency-check-report.json')) {
        return 'not run'
    }
    // the stage may have failed after writing a report (build #3: NVD update failed, report from a partial database)
    boolean completed = env.CI_DEPCHECK == 'ok'
    return DependencyCheckSummary.line(DependencyCheckSummary.count(readJSON(file: 'target/dependency-check-report.json')),
                                       completed) +
           ' (report: target/dependency-check-report.html in the build artifacts)'
}
