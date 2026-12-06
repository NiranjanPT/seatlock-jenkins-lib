package com.seatlock.ci

import com.cloudbees.groovy.cps.NonCPS

/**
 * SonarQube project keys per build. Community Edition analyses one branch per project: an analysis of a feature
 * branch under main's key would replace main's results. So main and release tags use the base key, every other
 * branch its own throwaway project "<base>-<branch>" (deleted by hand when the branch is gone).
 */
class SonarKeys implements Serializable {

    @NonCPS
    static String projectKey(String base, String kind, String branch) {
        if (kind == 'main' || kind == 'tag') {
            return base
        }
        // Sonar keys allow letters, digits, '-', '_', '.' and ':'; a branch like "ci/proof-x" becomes "ci-proof-x"
        String suffix = (branch ?: 'unknown').replaceAll(/[^A-Za-z0-9._-]/, '-')
        return "${base}-${suffix}".toString()
    }

    @NonCPS
    static String projectName(String base, String kind, String branch) {
        return (kind == 'main' || kind == 'tag') ? base : "${base} (branch ${branch})".toString()
    }
}
