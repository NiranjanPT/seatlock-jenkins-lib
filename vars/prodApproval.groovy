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
 * Every decision is recorded (build description, env.CI_PROD_APPROVAL, Slack). Since P16 "approved" also DEPLOYS, on an
 * executor taken only for that (node): ecrPromote (tag prod-<sha> in ECR) and gitopsBump(environment: 'prod'), which
 * commits the sha to charts/seatlock/values-aws.yaml. ArgoCD on the k3s instance rolls it out. Git only: if the EC2
 * instance is stopped, the build still succeeds and prod syncs when it starts. A failure of either step after an
 * approval fails the build (the approved version did not reach prod), and Slack says so.
 * Rejected or no answer: nothing is deployed, prod stays on its version.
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
    String deployed = null
    if (result.startsWith('approved')) {
        try {
            node {
                ecrPromote()
                gitopsBump(environment: 'prod')
            }
            deployed = env.CI_GITOPS_PROD
        } catch (err) {
            slack(cfg, 'danger', ProdApproval.deployFailedText(env.JOB_NAME, env.BUILD_NUMBER, sha, result, "${err}"))
            throw err
        }
    }
    echo "prod approval: ${result}. ${deployed ? 'Deployed: ' + deployed : 'Nothing deployed.'}"
    slack(cfg, deployed ? 'good' : 'warning',
          ProdApproval.resultText(env.JOB_NAME, env.BUILD_NUMBER, sha, result, minutes, deployed))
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
