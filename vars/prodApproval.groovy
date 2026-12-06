import com.cloudbees.groovy.cps.NonCPS
import com.seatlock.ci.ProdApproval

/**
 * Stage "Prod approval", main only. Run it OUTSIDE any agent (the Jenkinsfile's stage has `agent none`): a waiting
 * `input` then holds no executor, and with one executor the next build is not blocked by a human's coffee break.
 *
 * Asks "Promote <sha> to prod?" for cfg.approval.timeoutMinutes (15). Only cfg.approval.submitters may answer.
 *   approved -> recorded (who), build SUCCESS
 *   rejected -> recorded (who), build SUCCESS: dev is deployed, prod simply was not approved
 *   no answer within the timeout -> recorded as "not approved", build SUCCESS
 *   the build itself aborted -> rethrown, ABORTED as usual
 *
 * WHAT IT DOES IN P14: it records the decision (build description, env.CI_PROD_APPROVAL, Slack) and deploys NOTHING.
 * There is no prod environment until P16, when "approved" runs the same gitops bump against values-aws.yaml.
 */
def call() {
    if (env.CI_KIND != 'main') {
        echo "prod approval: only main builds are promoted (this is a ${env.CI_KIND} build)"
        return
    }
    def cfg = seatlockConfig()
    int minutes = cfg.approval.timeoutMinutes as int
    String sha = env.GIT_SHA ?: '?'
    slack(cfg, 'warning', ProdApproval.waitingText(env.JOB_NAME, env.BUILD_NUMBER, sha, env.BUILD_URL, minutes))

    String result
    try {
        timeout(time: minutes, unit: 'MINUTES') {
            // With only submitterParameter, input returns the approver's user id
            String approver = input(message: "Promote ${sha} to prod?", ok: 'Approve',
                                    submitter: cfg.approval.submitters, submitterParameter: 'APPROVER')
            result = "approved by ${approver}"
        }
    } catch (err) {
        // timeout and input end with a FlowInterruptedException; anything else is a real error
        Map why = interruption(err)
        if (why == null) {
            throw err
        }
        String outcome = ProdApproval.outcome(why.causes as List<String>)
        if (outcome == ProdApproval.ABORTED) {
            throw err
        }
        result = outcome == ProdApproval.REJECTED ? "rejected${why.user ? ' by ' + why.user : ''}" : ProdApproval.TIMEOUT
    }
    env.CI_PROD_APPROVAL = result
    currentBuild.description = "${currentBuild.description ?: ''} · prod: ${result}".toString()
    echo "prod approval: ${result}. Nothing deployed (prod exists from P16)."
    slack(cfg, result.startsWith('approved') ? 'good' : 'warning',
          ProdApproval.resultText(env.JOB_NAME, env.BUILD_NUMBER, sha, result, minutes))
}

/**
 * [causes: class names, user: who rejected] for a FlowInterruptedException, null for any other error. By class name,
 * so the library does not need the workflow-step-api classes at compile time (and its unit tests neither).
 */
@NonCPS
private Map interruption(Throwable err) {
    if (!err.getClass().name.endsWith('FlowInterruptedException')) {
        return null
    }
    List<String> names = []
    String user = null
    for (def cause : err.causes) {
        names << cause.getClass().name
        if (cause.metaClass.respondsTo(cause, 'getUser') && cause.user != null) {
            user = cause.user.id
        }
    }
    return [causes: names, user: user]
}

/** A Slack problem never changes the outcome */
private void slack(Map cfg, String color, String text) {
    try {
        slackSend(channel: cfg.slackChannel, color: color, message: text, failOnError: false)
    } catch (err) {
        echo "Slack notification failed (ignored): ${err}"
    }
}
