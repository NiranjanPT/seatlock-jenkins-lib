package com.seatlock.ci

import com.cloudbees.groovy.cps.NonCPS

/**
 * Counts per image from a Trivy JSON report (trivy image --format json --severity HIGH,CRITICAL).
 * Gate policy (the pipeline fails on it): CRITICAL with a fixed version available. Everything else is reported.
 */
class TrivySummary implements Serializable {

    /** @param report the parsed JSON ({ "Results": [ { "Vulnerabilities": [ {Severity, FixedVersion, ...} ] } ] }) */
    @NonCPS
    static Map count(String image, Map report) {
        Map c = [image: image, critical: 0, criticalFixable: 0, high: 0, highFixable: 0]
        for (Object result : (report?.Results ?: [])) {
            for (Object v : (result?.Vulnerabilities ?: [])) {
                boolean fixable = v?.FixedVersion ? true : false
                if (v?.Severity == 'CRITICAL') {
                    c.critical++
                    if (fixable) { c.criticalFixable++ }
                } else if (v?.Severity == 'HIGH') {
                    c.high++
                    if (fixable) { c.highFixable++ }
                }
            }
        }
        return c
    }

    @NonCPS
    static boolean failsGate(Map counts) {
        return counts.criticalFixable > 0
    }

    @NonCPS
    static String markdown(List<Map> counts) {
        StringBuilder sb = new StringBuilder()
        sb << '| Image | CRITICAL (fixable) | HIGH (fixable) | Gate |\n|---|---|---|---|\n'
        for (Map c : counts) {
            sb << "| ${c.image} | ${c.critical} (${c.criticalFixable}) | ${c.high} (${c.highFixable}) | " +
                  "${failsGate(c) ? 'FAIL' : 'pass'} |\n"
        }
        return sb.toString()
    }
}
