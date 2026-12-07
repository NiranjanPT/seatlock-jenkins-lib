package com.seatlock.ci

import com.cloudbees.groovy.cps.NonCPS

import java.time.Duration
import java.time.Instant

/**
 * The rules for the pipeline's external downloads (Trivy's vulnerability databases, the NVD data, base images):
 * what counts as a network failure, and when a cached copy is still good enough to go on with. Pure logic,
 * unit-tested.
 *
 * Policy: a download that keeps failing does not fail the build as long as the cache was refreshed within
 * MAX_CACHE_AGE_HOURS. The build then scans against that cache and says so loudly (summary + Slack). Without a
 * usable cache it fails: no silent scan against old or missing data.
 */
class Downloads implements Serializable {

    /** Two days: vulnerability databases are refreshed every few hours, a 48-hour-old copy still knows nearly all CVEs */
    static final int MAX_CACHE_AGE_HOURS = 48

    /**
     * Output of a failed `docker build`/`docker pull` that points at the network or the registry, not at our build:
     * these are worth one more attempt, a compile or test error is not.
     */
    @NonCPS
    static boolean isNetworkError(String output) {
        String o = (output ?: '').toLowerCase()
        return ['tls handshake timeout', 'i/o timeout', 'connection reset by peer', 'connection refused',
                'context deadline exceeded', 'failed to resolve source metadata', 'failed to do request',
                'temporary failure in name resolution', 'unexpected eof', 'toomanyrequests',
                '502 bad gateway', '503 service unavailable', '504 gateway timeout'].any { o.contains(it) }
    }

    /**
     * Hours since an ISO-8601 instant (Trivy's metadata.json "DownloadedAt", nanoseconds allowed), or null when the
     * value is missing or unreadable (= no usable cache).
     */
    @NonCPS
    static Long ageHours(String isoInstant, long nowMillis) {
        if (!isoInstant) {
            return null
        }
        try {
            return Duration.between(Instant.parse(isoInstant.trim()), Instant.ofEpochMilli(nowMillis)).toHours()
        } catch (Exception ignored) {
            return null
        }
    }

    /** Hours since a Unix time in seconds (the marker owaspScan writes after a successful NVD update), or null */
    @NonCPS
    static Long ageHoursFromEpochSeconds(String epochSeconds, long nowMillis) {
        String s = (epochSeconds ?: '').trim()
        if (!(s ==~ /\d+/)) {
            return null
        }
        return Duration.ofMillis(nowMillis - (s as long) * 1000L).toHours()
    }

    /**
     * After the download failed: [usable: true, warning: '...'] when the cache is recent enough, otherwise
     * [usable: false, error: '...'].
     */
    @NonCPS
    static Map fallback(String what, Long ageHours) {
        if (ageHours != null && ageHours >= 0 && ageHours < MAX_CACHE_AGE_HOURS) {
            return [usable : true,
                    warning: ("${what}: the download failed; scanned with the cached copy from ${ageHours} h ago " +
                              "(limit ${MAX_CACHE_AGE_HOURS} h)").toString()]
        }
        String cache = ageHours == null ? 'no cached copy' : "the cached copy is ${ageHours} h old (limit ${MAX_CACHE_AGE_HOURS} h)"
        return [usable: false, error: "${what}: the download failed and ${cache}: refusing to scan".toString()]
    }

    /**
     * True when an error means "the whole build was stopped" (rethrow it), false for a failed or timed-out download
     * (try again or fall back). The `timeout` step ends its body with a FlowInterruptedException too, so the cause
     * decides. By class name, like ProdApproval: no workflow classes needed at compile time.
     */
    @NonCPS
    static boolean isBuildAbort(Throwable err) {
        if (!err.getClass().name.endsWith('FlowInterruptedException')) {
            return false
        }
        return !err.causes.any { it.getClass().name.endsWith('TimeoutStepExecution$ExceededTimeout') }
    }
}
