package com.seatlock.ci

import com.cloudbees.groovy.cps.NonCPS

/** Turns the CI_TIME_* variables written by ciStep into an ordered table. */
class StageTimes implements Serializable {

    /** @param vars all environment variables of the build (only CI_TIME_* are read) */
    @NonCPS
    static List<Map> fromEnv(Map<String, String> vars) {
        List<Map> stages = []
        vars.each { String k, String v ->
            if (k.startsWith('CI_TIME_') && v) {
                String[] p = v.split('\\|', 3)
                stages << [start: p[0] as long, millis: p[1] as long, name: p[2]]
            }
        }
        return stages.sort { it.start }
    }

    @NonCPS
    static String format(long millis) {
        long s = Math.round(millis / 1000.0d)
        return s >= 60 ? "${s.intdiv(60)} min ${s % 60} s" : "${s} s"
    }
}
