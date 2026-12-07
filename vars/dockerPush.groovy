import com.seatlock.ci.ImageTags

/**
 * Stage "Push images" (main and release tags): every image under every tag of this build (env.IMAGE_TAGS, e.g.
 * <sha> + main-latest) to one registry. The login lives in a throwaway DOCKER_CONFIG inside the build's temp directory,
 * never in the controller's ~/.docker, and is removed in any case.
 *
 *   dockerPush()                    Nexus (localhost:8092), as the deploy user nexus-deploy: dev (minikube) pulls here
 *   dockerPush(registry: 'ecr')     Amazon ECR (P16): prod (k3s on EC2) pulls here with its instance profile. Login
 *                                   with `aws ecr get-login-password` and the Secret-text keys of IAM user jenkins-ci
 *                                   (a 12-hour token, piped to docker login; the keys only live in this step's env)
 *
 * The images are the ones dockerBuildAll built (env.CI_IMAGES) and Trivy scanned: for ECR they are only re-tagged
 * (<ecr>/seatlock/<name>:<tag>), so both registries hold the same image IDs.
 *
 * Pushes run strictly one after another (one image, one tag at a time; the daemon's max-concurrent-uploads limits
 * the layers within a push). Each push is tried up to 5 times with growing pauses (15, 30, 60, 120 s): build #17's
 * gateway push to ECR failed 3 times on a slow uplink (timeout, then connection resets on different layers), and
 * a retried push resumes cheaply because the layers that made it are "already present". Every push logs, per layer,
 * whether it was already there, mounted from a sibling repository (ECR blob mounting: the Spring images share their
 * JRE layers) or uploaded.
 * Sets env.CI_PUSHED / env.CI_DIGESTS (Nexus) or env.CI_PUSHED_ECR / env.CI_DIGESTS_ECR (ECR).
 */
def call(Map args = [:]) {
    ciStep {
        def cfg = seatlockConfig()
        String which = args.registry ?: 'nexus'
        if (!(which in ['nexus', 'ecr'])) {
            error("dockerPush: unknown registry '${which}' (nexus or ecr)")
        }
        boolean ecr = which == 'ecr'
        String registry = ecr ? cfg.ecr.registry : cfg.registry
        List<String> tags = env.IMAGE_TAGS.split(',') as List
        List<String> built = env.CI_IMAGES.split(',') as List
        List<String> pushed = []
        List<String> digests = []
        List creds = ecr ?
            [string(credentialsId: cfg.ecr.accessKeyId, variable: 'AWS_ACCESS_KEY_ID'),
             string(credentialsId: cfg.ecr.secretKey, variable: 'AWS_SECRET_ACCESS_KEY')] :
            [usernamePassword(credentialsId: cfg.credentials.nexus,
                              usernameVariable: 'NEXUS_USER', passwordVariable: 'NEXUS_PASS')]
        // AWS_EC2_METADATA_DISABLED: the CLI must use the keys above, never look for an instance role
        List extraEnv = ecr ? ["AWS_DEFAULT_REGION=${cfg.ecr.region}", 'AWS_EC2_METADATA_DISABLED=true'] : []
        withCredentials(creds) {
            withEnv(["DOCKER_CONFIG=${pwd(tmp: true)}/docker-config-${which}"] + extraEnv) {
                try {
                    String login = ecr ?
                        "aws ecr get-login-password --region ${cfg.ecr.region} | " +
                        "docker login ${registry} --username AWS --password-stdin" :
                        'printf "%s" "$NEXUS_PASS" | ' +
                        "docker login ${registry} --username \"\$NEXUS_USER\" --password-stdin"
                    sh label: "docker login ${registry}", script: 'mkdir -p "$DOCKER_CONFIG" && ' + login
                    for (String ref : built) {
                        String repository = ImageTags.inRegistry(ImageTags.repository(ref), registry)
                        for (String tag : tags) {
                            String target = "${repository}:${tag}"
                            if (target != ref) {
                                sh "docker tag ${ref} ${target}"
                            }
                            pushWithRetries(target)
                            pushed << target
                        }
                        // The digest this registry stored (RepoDigests has one entry per registry the image is in)
                        digests << sh(returnStdout: true, script:
                            "docker image inspect --format '{{range .RepoDigests}}{{println .}}{{end}}' ${ref} | " +
                            "grep -F '${repository}@' | head -1").trim()
                    }
                } finally {
                    sh label: 'docker logout', script:
                        "docker logout ${registry} >/dev/null 2>&1 || true; " +
                        'rm -f "$DOCKER_CONFIG/config.json"; rmdir "$DOCKER_CONFIG" 2>/dev/null || true'
                }
            }
        }
        String suffix = ecr ? '_ECR' : ''
        env[('CI_PUSHED' + suffix)] = pushed.join(',')
        env[('CI_DIGESTS' + suffix)] = digests.join(',')
    }
}

/** One `docker push`, up to PUSH_ATTEMPTS times; the per-layer outcome of the successful attempt is logged */
private void pushWithRetries(String target) {
    List<Integer> pauses = ImageTags.PUSH_PAUSES_SECONDS
    int attempts = pauses.size() + 1
    String log = "${pwd(tmp: true)}/docker-push.log"
    for (int attempt = 1; attempt <= attempts; attempt++) {
        int status = sh(label: "docker push ${target}${attempt > 1 ? " (attempt ${attempt}/${attempts})" : ''}",
                        returnStatus: true,
                        script: "#!/bin/bash\nset -o pipefail\ndocker push ${target} 2>&1 | grep -v -E 'Preparing|Waiting' | tee '${log}'")
        if (status == 0) {
            echo "docker push ${target}: ${ImageTags.layerSummary(readFile(log))}"
            return
        }
        if (attempt == attempts) {
            error("docker push ${target} failed ${attempts} times")
        }
        int pause = pauses[attempt - 1]
        echo "docker push ${target} failed (attempt ${attempt}/${attempts}), next attempt in ${pause} s"
        sleep(time: pause, unit: 'SECONDS')
    }
}
