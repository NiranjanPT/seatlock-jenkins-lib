package com.seatlock.ci

import com.cloudbees.groovy.cps.NonCPS

/**
 * When to tell Slack, and what. Pure logic, unit-tested.
 * Sent: failure, unstable and "back to normal" (fixed) on every branch; success only on main and release tags.
 */
class SlackMessage implements Serializable {

    @NonCPS
    static boolean shouldSend(String result, String previousResult, String kind) {
        if (result == 'FAILURE' || result == 'UNSTABLE') {
            return true
        }
        if (result == 'SUCCESS') {
            boolean fixed = previousResult != null && previousResult != 'SUCCESS'
            return fixed || kind == 'main' || kind == 'tag'
        }
        return false   // ABORTED / NOT_BUILT: someone stopped it on purpose
    }

    @NonCPS
    static String color(String result) {
        switch (result) {
            case 'SUCCESS': return 'good'
            case 'UNSTABLE': return 'warning'
            default: return 'danger'
        }
    }

    /**
     * @param b [result, previousResult, job, branch, number, url, sha, version, duration, failedStage,
     *           gateBackend, gateFrontend, images (List), tests, coverage, gitops, warnings (one per line)]
     */
    @NonCPS
    static String text(Map b) {
        boolean fixed = b.result == 'SUCCESS' && b.previousResult != null && b.previousResult != 'SUCCESS'
        String status = fixed ? 'BACK TO NORMAL' : b.result
        List<String> lines = []
        lines << "*${status}*: ${b.job} #${b.number} (branch `${b.branch}`, `${b.sha}`, ${b.version}) in ${b.duration}"
        if (b.result != 'SUCCESS') {
            lines << "Failing stage: *${b.failedStage ?: 'unknown'}*"
        }
        lines << "Quality gates: backend ${b.gateBackend ?: 'not reached'} · frontend ${b.gateFrontend ?: 'not reached'}"
        if (b.tests) {
            lines << "Tests: ${b.tests}"
        }
        if (b.coverage) {
            lines << "Coverage: ${b.coverage}"
        }
        if (b.images) {
            lines << "Images: ${b.images.join(', ')}"
        }
        if (b.gitops) {
            lines << "Deploy: ${b.gitops}"
        }
        if (b.warnings) {
            lines << ":warning: ${(b.warnings as String).split('\n').join(' · ')}"
        }
        lines << "<${b.url}|Open the build>"
        return lines.join('\n')
    }
}
