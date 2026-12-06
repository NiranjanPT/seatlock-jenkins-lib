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

    /**
     * Where each scanner writes report-task.txt (projectKey, ceTaskId): the Maven scanner into target/sonar, the
     * sonar-scanner CLI into frontend/.scannerwork (its sonar.working.directory). The Jenkins Sonar plugin finds the
     * task to wait for by searching the workspace for this file and takes the FIRST one it finds.
     */
    @NonCPS
    static String reportTaskFile(String project) {
        switch (project) {
            case 'backend': return 'target/sonar/report-task.txt'
            case 'frontend': return 'frontend/.scannerwork/report-task.txt'
            default: throw new IllegalArgumentException("unknown Sonar project '${project}'")
        }
    }

    @NonCPS
    static String projectName(String base, String kind, String branch) {
        return (kind == 'main' || kind == 'tag') ? base : "${base} (branch ${branch})".toString()
    }
}
