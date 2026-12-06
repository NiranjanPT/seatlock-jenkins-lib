/**
 * Waits for SonarQube's verdict on the analysis just made (the webhook to /sonarqube-webhook/ ends the wait; up to
 * 10 minutes) and fails the build unless the gate is OK. Same effect as waitForQualityGate(abortPipeline: true), but
 * the status is recorded first (env.SONAR_GATE_BACKEND / _FRONTEND) for the summary and Slack.
 */
def call(String project) {
    ciStep {
        timeout(time: 10, unit: 'MINUTES') {
            def gate = waitForQualityGate(abortPipeline: false)
            env["SONAR_GATE_${project.toUpperCase()}".toString()] = gate.status
            echo "SonarQube quality gate (${project}): ${gate.status}"
            if (gate.status != 'OK') {
                error "SonarQube quality gate failed for ${project}: ${gate.status} " +
                      "(http://localhost:9000/dashboard?id=${env["SONAR_KEY_${project.toUpperCase()}".toString()]})"
            }
        }
    }
}
