package com.seatlock.ci

import com.cloudbees.groovy.cps.NonCPS

/**
 * The outcome of the manual prod approval (vars/prodApproval), from the causes of the interruption that ended the
 * `input` step. Pure logic, unit-tested with the causes' class names.
 */
class ProdApproval implements Serializable {

    static final String TIMEOUT = 'timed out'
    static final String REJECTED = 'rejected'
    static final String ABORTED = 'aborted'

    /**
     * @param causeClassNames class names of FlowInterruptedException.causes
     * @return TIMEOUT (timeout step expired), REJECTED (someone clicked Abort on the prompt) or ABORTED (the whole
     *         build was stopped: the caller rethrows, so the build ends ABORTED as usual)
     */
    @NonCPS
    static String outcome(List<String> causeClassNames) {
        if (causeClassNames.any { it.endsWith('TimeoutStepExecution$ExceededTimeout') }) {
            return TIMEOUT
        }
        if (causeClassNames.any { it.endsWith('.Rejection') }) {
            return REJECTED
        }
        return ABORTED
    }

    @NonCPS
    static String waitingText(String job, String number, String sha, String url, int minutes) {
        return "*Prod approval*: ${job} #${number} (`${sha}`) waits ${minutes} min for a decision. " +
               "<${url}input/|Approve or reject>".toString()
    }

    /**
     * The decision and what it did. `deployed` = gitopsBump's sentence (env.CI_GITOPS_PROD) after an approval,
     * null when nothing was deployed (rejected, timed out).
     */
    @NonCPS
    static String resultText(String job, String number, String sha, String result, int minutes, String deployed) {
        String what = result == TIMEOUT ? "not approved (no decision within ${minutes} min)" : result
        String effect = deployed ?
            "Deployed: ${deployed}; ArgoCD rolls it out on the k3s instance (at its next start if it is stopped)." :
            'Nothing deployed: prod stays on its current version.'
        return "*Prod approval*: ${job} #${number} (`${sha}`) ${what}. ${effect}".toString()
    }

    /** Approved, but the ECR tag or the gitops commit failed: the approved version is NOT in prod */
    @NonCPS
    static String deployFailedText(String job, String number, String sha, String result, String error) {
        return ("*Prod deploy FAILED*: ${job} #${number} (`${sha}`) ${result}, but the deployment did not complete: " +
                "${error}. Prod stays on its current version.").toString()
    }
}
