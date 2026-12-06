package com.seatlock.ci

import com.cloudbees.groovy.cps.NonCPS

/** Line coverage from the report files the build already writes (for the build summary and Slack). */
class CoverageMath implements Serializable {

    /** Report-level LINE counter of a JaCoCo XML report: [missed, covered]. The last LINE counter is the report's. */
    @NonCPS
    static List<Integer> jacocoLines(String xml) {
        def m = (xml =~ /<counter type="LINE" missed="(\d+)" covered="(\d+)"\/>/)
        List<Integer> last = null
        while (m.find()) {
            last = [m.group(1) as Integer, m.group(2) as Integer]
        }
        if (last == null) {
            throw new IllegalArgumentException('No LINE counter in the JaCoCo report')
        }
        return last
    }

    /** Sum over several modules' reports, as a percentage with one decimal ("94.3") */
    @NonCPS
    static String jacocoPercent(List<String> xmls) {
        long missed = 0, covered = 0
        for (String xml : xmls) {
            List<Integer> mc = jacocoLines(xml)
            missed += mc[0]
            covered += mc[1]
        }
        return percent(covered, missed + covered)
    }

    /** Cobertura's root line-rate ("0.9271") as a percentage ("92.7") */
    @NonCPS
    static String coberturaPercent(String xml) {
        def m = (xml =~ /<coverage[^>]*\sline-rate="([0-9.]+)"/)
        if (!m.find()) {
            throw new IllegalArgumentException('No line-rate in the Cobertura report')
        }
        return String.format(Locale.ROOT, '%.1f', (m.group(1) as BigDecimal) * 100)
    }

    @NonCPS
    static String percent(long part, long total) {
        return total == 0 ? 'n/a' : String.format(Locale.ROOT, '%.1f', 100.0d * part / total)
    }
}
