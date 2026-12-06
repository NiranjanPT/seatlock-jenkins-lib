/**
 * Runs the Maven wrapper in the pinned Maven agent container, on this node and in this workspace (docker-workflow
 * shares the controller's volumes, so no extra executor is needed). Used by every Maven step.
 *
 *   mavenRun('test')
 *   mavenRun('verify -DskipUTs', [label: '...', mavenOpts: '-Xmx1g', dockerArgs: ['-v vol:/path']])
 *
 * Container setup:
 * - --network seatlock-devtools: reach nexus:8081 (the Maven mirror from the managed settings.xml) and sonarqube:9000;
 * - the docker group (from the socket) + host.docker.internal: Testcontainers talks to the host's daemon through the
 *   shared socket, and reaches the ports its containers publish on the host through the host gateway
 *   (TESTCONTAINERS_HOST_OVERRIDE). Ryuk stays on and removes those containers when the test JVM ends;
 * - the seatlock-ci-m2 volume: the local repository, the wrapper's Maven and HOME (Testcontainers' settings file);
 * - Maven Resolver file locks: two Maven processes (Sonar and Dependency-Check run in parallel) share the repository.
 */
def call(String goals, Map opts = [:]) {
    def cfg = seatlockConfig()
    String dockerGid = sh(script: 'stat -c %g /var/run/docker.sock', returnStdout: true).trim()
    List<String> args = [
        "--network ${cfg.network}",
        "--group-add ${dockerGid}",
        '--add-host host.docker.internal:host-gateway',
        "-v ${cfg.volumes.m2}:/cache/m2",
    ] + (opts.dockerArgs ?: [])
    List<String> envs = [
        'HOME=/cache/m2/home',
        'MAVEN_USER_HOME=/cache/m2',
        "MAVEN_OPTS=${opts.mavenOpts ?: '-Xmx768m'}",
        'TESTCONTAINERS_HOST_OVERRIDE=host.docker.internal',
    ]
    configFileProvider([configFile(fileId: cfg.mavenSettingsId, variable: 'MAVEN_SETTINGS')]) {
        docker.image(cfg.images.maven).inside(args.join(' ')) {
            withEnv(envs) {
                sh label: (opts.label ?: "mvn ${goals}"), script: """
                    mkdir -p "\$HOME"
                    ./mvnw -B -ntp -s "\$MAVEN_SETTINGS" \\
                      -Dmaven.repo.local=/cache/m2/repository \\
                      -Daether.syncContext.named.factory=file-lock \\
                      -Daether.syncContext.named.nameMapper=file-gav \\
                      ${goals}
                """
            }
        }
    }
}
