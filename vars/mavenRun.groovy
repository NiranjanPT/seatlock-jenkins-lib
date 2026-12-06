/**
 * Runs Maven in the pinned Maven agent container, on this node and in this workspace (docker-workflow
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
 * - Maven Resolver file locks: two Maven processes (Sonar and Dependency-Check run in parallel) share the repository;
 * - -U: Maven caches a failed download ("not found") in the local repository and by default does not ask again until
 *   the next day. Build #2 hit a transient DNS failure inside Nexus (UnknownHostException: repo1.maven.org, "Try
 *   again"): Nexus answered "not found" for one jar, and without -U every later build would have failed on it too.
 *   -U re-checks missing artifacts (and snapshots) each build; artifacts already in the cache are not downloaded again.
 *
 * - HTTP retries (Maven Resolver 1.9.27, transport-http): up to 5 retries instead of 3, and besides 429/503 also 502/504,
 *   the answers a proxy like Nexus gives while its upstream is unreachable. Retried: I/O errors (connection reset,
 *   timeout) and those status codes. NOT retried: a 404, which is a final answer. Build #2's failure was such a 404,
 *   produced by Nexus after a DNS failure; that cause is fixed in Nexus itself (public resolvers, devtools compose).
 *
 * Maven itself: the image's `mvn`, not `./mvnw`. The wrapper (distributionType=only-script) verifies the SHA-256 of the
 * Maven .zip and needs `unzip` for it; the official Maven images have no unzip, so the wrapper fell back to the
 * .tar.gz and failed its checksum check (build #1). The image already contains Maven, pinned by its tag; a guard
 * compares it with the version in .mvn/wrapper/maven-wrapper.properties and fails the step if they ever differ, so CI
 * and local builds stay on the same Maven.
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
                    want=\$(sed -n 's#.*/apache-maven/\\([0-9.]*\\)/.*#\\1#p' .mvn/wrapper/maven-wrapper.properties)
                    have=\$(mvn -v | sed -n '1s/^Apache Maven \\([0-9.]*\\).*/\\1/p')
                    if [ "\$want" != "\$have" ]; then
                      echo "Maven in the agent image (\$have) differs from the wrapper's (\$want): update seatlockConfig images.maven" >&2
                      exit 1
                    fi
                    mvn -B -ntp -U -s "\$MAVEN_SETTINGS" \\
                      -Dmaven.repo.local=/cache/m2/repository \\
                      -Daether.syncContext.named.factory=file-lock \\
                      -Daether.syncContext.named.nameMapper=file-gav \\
                      -Daether.connector.http.retryHandler.count=5 \\
                      -Daether.connector.http.retryHandler.serviceUnavailable=429,502,503,504 \\
                      ${goals}
                """
            }
        }
    }
}
