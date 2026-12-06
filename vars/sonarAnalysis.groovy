import com.seatlock.ci.SonarKeys

/**
 * SonarQube analysis of 'backend' (Maven scanner on the compiled classes + JaCoCo XML) or 'frontend' (sonar-scanner
 * CLI + lcov). Two projects, because Community Edition cannot merge two scanners into one. On branches other than
 * main the analysis goes to a throwaway project (com.seatlock.ci.SonarKeys), so main's results are never replaced.
 * Always followed by qualityGate(project).
 */
def call(String project) {
    ciStep {
        if (!(project in ['backend', 'frontend'])) {
            error "sonarAnalysis: unknown project '${project}'"
        }
        def cfg = seatlockConfig()
        String key = SonarKeys.projectKey("seatlock-${project}", env.CI_KIND, env.BRANCH_NAME)
        String name = SonarKeys.projectName("SeatLock ${project}", env.CI_KIND, env.BRANCH_NAME)
        env["SONAR_KEY_${project.toUpperCase()}".toString()] = key
        // Exactly one report-task.txt may exist when qualityGate runs: the Sonar plugin takes the first one it finds
        // in the workspace, so with both present the frontend gate could check the backend's analysis (build #4
        // logged "Found multiple 'report-task.txt'"). The backend gate has already run when the frontend analysis
        // starts (sequential sub-stages), so its file is no longer needed; a stale file of our own goes too.
        sh label: 'Remove earlier Sonar report-task files',
           script: "rm -f ${SonarKeys.reportTaskFile('backend')} ${SonarKeys.reportTaskFile('frontend')}"
        withSonarQubeEnv(cfg.sonarServer) {
            if (project == 'backend') {
                // SONARQUBE_SCANNER_PARAMS (server URL + token) is read by the Maven plugin from the environment.
                // `compile` first, in the same Maven call: a goal run alone (no lifecycle phase) cannot resolve the
                // reactor module `common` ("could not be resolved at this point of the build", build #3), so Sonar
                // analysed every service without common's types ("Unresolved imports/types") and rules that need
                // type information could miss issues. With `compile` in the session Maven hands out
                // common/target/classes; the classes are already up to date, so nothing is recompiled.
                mavenRun("compile org.sonarsource.scanner.maven:sonar-maven-plugin:sonar -Dsonar.projectKey=${key} " +
                         "'-Dsonar.projectName=${name}' -Dsonar.projectVersion=${env.VERSION}",
                         [label: "Sonar analysis ${key}", mavenOpts: '-Xmx1g'])
            } else {
                // The image's entrypoint would run the scanner at once; docker-workflow needs a plain shell container
                docker.image(cfg.images.sonarScanner).inside("--network ${cfg.network} --entrypoint=") {
                    dir('frontend') {
                        withEnv(['SONAR_USER_HOME=/tmp/sonar-home']) {
                            sh label: "Sonar analysis ${key}", script: """
                                export SONAR_TOKEN="\$SONAR_AUTH_TOKEN"
                                sonar-scanner -Dsonar.host.url="\$SONAR_HOST_URL" -Dsonar.projectKey=${key} \\
                                  '-Dsonar.projectName=${name}' -Dsonar.projectVersion=${env.VERSION} \\
                                  -Dsonar.working.directory=.scannerwork
                            """
                        }
                    }
                }
            }
        }
    }
}
