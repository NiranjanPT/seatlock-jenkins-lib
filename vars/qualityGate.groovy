import com.seatlock.ci.SonarKeys

/**
 * Waits for SonarQube's verdict on the analysis just made (the webhook to /sonarqube-webhook/ ends the wait; up to
 * 10 minutes) and fails the build unless the gate is OK. Same effect as waitForQualityGate(abortPipeline: true), but
 * the status is recorded first (env.SONAR_GATE_BACKEND / _FRONTEND) for the summary and Slack.
 *
 * Before waiting it checks and logs WHICH analysis is gated: the only report-task.txt in the workspace must be this
 * project's (the Sonar plugin takes the first one it finds), and the log names the project key and the analysis task
 * id, which the plugin's own "Checking status of SonarQube task '<id>'" line then matches.
 *
 * On a failed gate it prints WHY into the build log: the failing conditions (actual value vs threshold) and the open
 * reliability/security issues (rule, file:line, message), read with the build's own Sonar credentials. Without this
 * the log only says "ERROR" and the answer is behind a login.
 */
def call(String project) {
    ciStep {
        String key = env["SONAR_KEY_${project.toUpperCase()}".toString()]
        String file = SonarKeys.reportTaskFile(project)
        List<String> found = findFiles(glob: '**/report-task.txt', excludes: '**/node_modules/**').collect { it.path.toString() }
        if (found != [file]) {
            error "qualityGate(${project}): expected exactly ${file}, found ${found}; the gate could check another analysis"
        }
        def task = readProperties(file: file)
        if (task.projectKey != key) {
            error "qualityGate(${project}): ${file} is for project '${task.projectKey}', expected '${key}'"
        }
        echo "Quality gate: project ${key}, analysis task ${task.ceTaskId} (${file})"
        def gate
        timeout(time: 10, unit: 'MINUTES') {
            gate = waitForQualityGate(abortPipeline: false)
        }
        env["SONAR_GATE_${project.toUpperCase()}".toString()] = gate.status
        echo "SonarQube quality gate (${project}, ${key}, task ${task.ceTaskId}): ${gate.status}"
        if (gate.status != 'OK') {
            explain(key)
            error "SonarQube quality gate failed for ${project}: ${gate.status} (http://localhost:9000/dashboard?id=${key})"
        }
    }
}

/** Failing conditions + open reliability/security issues of a project; never fails the build itself. */
private void explain(String key) {
    try {
        def cfg = seatlockConfig()
        withSonarQubeEnv(cfg.sonarServer) {
            // `#!/bin/sh -e` instead of Jenkins' default `sh -xe`: no xtrace, so the token never appears in the log;
            // curl reads it from a config on stdin, so it is not on a command line either. The controller is on the
            // seatlock-devtools network, so SONAR_HOST_URL (http://sonarqube:9000) resolves here.
            String status = sh(returnStdout: true, script: """#!/bin/sh -e
                printf 'user = "%s:"\\n' "\$SONAR_AUTH_TOKEN" | curl -sS -K - \\
                  "\$SONAR_HOST_URL/api/qualitygates/project_status?projectKey=${key}"
            """)
            String issues = sh(returnStdout: true, script: """#!/bin/sh -e
                printf 'user = "%s:"\\n' "\$SONAR_AUTH_TOKEN" | curl -sS -K - \\
                  "\$SONAR_HOST_URL/api/issues/search?componentKeys=${key}&impactSoftwareQualities=RELIABILITY,SECURITY&issueStatuses=OPEN,CONFIRMED&ps=50"
            """)
            StringBuilder out = new StringBuilder("Why the gate failed (${key}):\n")
            for (def c : (readJSON(text: status).projectStatus?.conditions ?: [])) {
                if (c.status != 'OK') {
                    out << "  - ${c.metricKey}: ${c.actualValue} (fails when ${c.comparator} ${c.errorThreshold})\n"
                }
            }
            def found = readJSON(text: issues)
            out << "Open reliability/security issues: ${found.total ?: 0}\n"
            for (def i : (found.issues ?: [])) {
                String file = (i.component ?: '').toString().replaceFirst(/^[^:]*:/, '')
                String sev = i.severity ?: (i.impacts ? i.impacts[0].severity : '?')
                out << "  - [${sev}] ${i.rule} ${file}:${i.line ?: '-'} ${i.message}\n"
            }
            echo out.toString()
        }
    } catch (err) {
        echo "Could not read the gate details from SonarQube: ${err}"
    }
}
