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

    /** What the approval means today, said in every message: until P16 there is no prod environment to deploy */
    @NonCPS
    static String resultText(String job, String number, String sha, String result, int minutes) {
        String what = result == TIMEOUT ? "not approved (no decision within ${minutes} min)" : result
        return ("*Prod approval*: ${job} #${number} (`${sha}`) ${what}. " +
                'Nothing deployed: prod (values-aws.yaml) exists from P16; this build only records the decision.').toString()
    }
}
