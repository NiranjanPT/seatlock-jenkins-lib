/**
 * Records a warning that does not fail the build but must not go unnoticed (e.g. "scanned with a cached vulnerability
 * database because the download failed"). Collected in env.CI_WARNINGS (one per line); buildSummary and notifySlack
 * show them. Also echoed at once, so the log has it where it happened.
 *
 *   ciWarn 'Trivy DB: ...'
 */
def call(String message) {
    echo "WARNING: ${message}"
    env.CI_WARNINGS = env.CI_WARNINGS ? "${env.CI_WARNINGS}\n${message}".toString() : message
}
