package com.seatlock.ci

import com.cloudbees.groovy.cps.NonCPS

/** Distinct vulnerabilities per severity from Dependency-Check's JSON report (target/dependency-check-report.json). */
class DependencyCheckSummary implements Serializable {

    @NonCPS
    static Map count(Map report) {
        Map<String, Set<String>> bySeverity = [CRITICAL: [] as Set, HIGH: [] as Set, MEDIUM: [] as Set, LOW: [] as Set]
        int vulnerableDependencies = 0
        for (Object dep : (report?.dependencies ?: [])) {
            List vulns = (dep?.vulnerabilities ?: []) as List
            if (vulns) {
                vulnerableDependencies++
            }
            for (Object v : vulns) {
                String sev = (v?.severity ?: 'LOW').toString().toUpperCase()
                if (sev == 'MODERATE') {
                    sev = 'MEDIUM'
                }
                // containsKey, not `?:`: an empty Set is false in Groovy, so `bySeverity[sev] ?: ...` would drop
                // the first CVE of every severity into LOW
                (bySeverity.containsKey(sev) ? bySeverity[sev] : bySeverity.LOW) << (v?.name ?: '?').toString()
            }
        }
        return [critical  : bySeverity.CRITICAL.size(), high: bySeverity.HIGH.size(),
                medium    : bySeverity.MEDIUM.size(), low: bySeverity.LOW.size(),
                vulnerable: vulnerableDependencies, scanned: (report?.dependencies ?: []).size()]
    }

    /**
     * One line for the build summary. {@code completed} is false when the stage did not finish (for example the NVD
     * update failed): the report may still exist, but it was built from incomplete data, so the counts are flagged.
     */
    @NonCPS
    static String line(Map c, boolean completed = true) {
        String counts = "${c.critical} critical, ${c.high} high, ${c.medium} medium, ${c.low} low " +
                        "(distinct CVEs; ${c.vulnerable} of ${c.scanned} dependencies vulnerable)"
        return completed ? counts : "stage FAILED, counts not trustworthy: ${counts}"
    }
}
