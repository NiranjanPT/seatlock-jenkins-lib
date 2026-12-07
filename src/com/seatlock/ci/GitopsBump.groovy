package com.seatlock.ci

import com.cloudbees.groovy.cps.NonCPS

/**
 * The rules of the gitops bump (vars/gitopsBump): when it runs, what it writes, how it reads git's answer.
 * Pure logic, unit-tested.
 */
class GitopsBump implements Serializable {

    /** Only main deploys (dev at once, prod after the approval): branch builds publish nothing */
    @NonCPS
    static boolean shouldRun(String kind) {
        return kind == 'main'
    }

    /** The env variable names a bump sets: CI_GITOPS for dev (unchanged since P14), CI_GITOPS_<ENV> for the others */
    @NonCPS
    static String envPrefix(String environment) {
        return environment == 'dev' ? 'CI_GITOPS' : "CI_GITOPS_${environment.toUpperCase()}".toString()
    }

    /** yq expression: the one key CI owns in values-<env>.yaml; the value comes from the TAG environment variable */
    @NonCPS
    static String yqSet(String key) {
        return "${key} = strenv(TAG)".toString()
    }

    /** Conventional Commit, with the build that produced the images in the body */
    @NonCPS
    static String commitMessage(String env, String sha, String buildUrl) {
        return "chore(${env}): seatlock ${sha}\n\nImages built, tested and scanned by ${buildUrl}\n".toString()
    }

    /** git push refused because the remote moved on (someone else pushed first): fetch, re-apply, try again */
    @NonCPS
    static boolean isRejectedPush(String output) {
        String o = output ?: ''
        return o.contains('[rejected]') || o.contains('non-fast-forward') || o.contains('fetch first') ||
               o.contains('cannot lock ref')
    }

    /** https://github.com/o/r.git + abc1234 -> https://github.com/o/r/commit/abc1234 */
    @NonCPS
    static String commitUrl(String repoUrl, String commit) {
        return "${repoUrl.replaceAll(/\.git$/, '')}/commit/${commit}".toString()
    }
}
