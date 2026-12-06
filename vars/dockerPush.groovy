import com.seatlock.ci.ImageTags

/**
 * Stage "Push images" (main and release tags): every image under every tag of this build (env.IMAGE_TAGS, e.g.
 * <sha> + main-latest) to the Nexus Docker registry, as the deploy user. The login lives in a throwaway DOCKER_CONFIG
 * inside the build's temp directory, never in the controller's ~/.docker, and is removed in any case.
 * Sets env.CI_PUSHED (references) and env.CI_DIGESTS (repository@sha256:...).
 */
def call() {
    ciStep {
        def cfg = seatlockConfig()
        List<String> tags = env.IMAGE_TAGS.split(',') as List
        List<String> built = env.CI_IMAGES.split(',') as List
        List<String> pushed = []
        List<String> digests = []
        withCredentials([usernamePassword(credentialsId: cfg.credentials.nexus,
                                          usernameVariable: 'NEXUS_USER', passwordVariable: 'NEXUS_PASS')]) {
            withEnv(["DOCKER_CONFIG=${pwd(tmp: true)}/docker-config"]) {
                try {
                    sh label: "docker login ${cfg.registry}", script:
                        'mkdir -p "$DOCKER_CONFIG" && printf "%s" "$NEXUS_PASS" | ' +
                        "docker login ${cfg.registry} --username \"\$NEXUS_USER\" --password-stdin"
                    for (String ref : built) {
                        for (String tag : tags) {
                            String target = "${ImageTags.repository(ref)}:${tag}"
                            if (target != ref) {
                                sh "docker tag ${ref} ${target}"
                            }
                            sh label: "docker push ${target}", script: "docker push --quiet ${target}"
                            pushed << target
                        }
                        digests << sh(returnStdout: true, script:
                            "docker image inspect --format '{{range .RepoDigests}}{{println .}}{{end}}' ${ref} | head -1").trim()
                    }
                } finally {
                    sh label: 'docker logout', script:
                        "docker logout ${cfg.registry} >/dev/null 2>&1 || true; " +
                        'rm -f "$DOCKER_CONFIG/config.json"; rmdir "$DOCKER_CONFIG" 2>/dev/null || true'
                }
            }
        }
        env.CI_PUSHED = pushed.join(',')
        env.CI_DIGESTS = digests.join(',')
    }
}
