import com.seatlock.ci.SlackMessage

/**
 * post/always (last): tells #seatlock-ci about failures, unstable builds and the first green build after a red one
 * on any branch, and about every green build of main and release tags (com.seatlock.ci.SlackMessage). The message
 * names the failing stage and both quality gates. A Slack problem never fails the build.
 */
def call() {
    try {
        String result = currentBuild.currentResult
        String previous = currentBuild.previousBuild?.result
        if (!SlackMessage.shouldSend(result, previous, env.CI_KIND)) {
            echo "Slack: nothing to report (${result}, ${env.CI_KIND ?: '?'} build)"
            return
        }
        def cfg = seatlockConfig()
        List<String> tests = []
        if (env.CI_TESTS_BACKEND) {
            tests << "backend ${env.CI_TESTS_BACKEND}"
        }
        if (env.CI_TESTS_FRONTEND) {
            tests << "frontend ${env.CI_TESTS_FRONTEND}"
        }
        // the moving tags (main-latest, a release version) say more in a chat line than the sha
        List<String> images = []
        for (String list : [env.CI_PUSHED, env.CI_PUSHED_ECR]) {
            for (String ref : (list ? list.split(',') : [])) {
                if (!ref.endsWith(":${env.GIT_SHA}")) {
                    images << ref
                }
            }
        }
        String text = SlackMessage.text([
            result      : result,
            previousResult: previous,
            job         : env.JOB_NAME,
            branch      : env.BRANCH_NAME,
            number      : env.BUILD_NUMBER,
            url         : env.BUILD_URL,
            sha         : env.GIT_SHA ?: '?',
            version     : env.VERSION ?: '?',
            duration    : currentBuild.durationString.replace(' and counting', ''),
            failedStage : env.CI_FAILED_STAGE,
            gateBackend : env.SONAR_GATE_BACKEND,
            gateFrontend: env.SONAR_GATE_FRONTEND,
            tests       : tests.join(' · '),
            coverage    : env.CI_COVERAGE,
            images      : images,
            gitops      : env.CI_GITOPS,
            warnings    : env.CI_WARNINGS,
        ])
        def response = slackSend(channel: cfg.slackChannel, color: SlackMessage.color(result), message: text, failOnError: false)
        // Slack's message timestamp is the proof of delivery (the step only logs an error when Slack refuses)
        echo(response?.ts ? "Slack: sent to ${cfg.slackChannel} (ts ${response.ts})" : 'Slack: not confirmed (no message ts)')
    } catch (err) {
        echo "Slack notification failed (the build result is not affected): ${err}"
    }
}
