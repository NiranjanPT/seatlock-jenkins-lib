import com.seatlock.ci.Downloads
import com.seatlock.ci.ImageTags

/**
 * Stage "Docker build": the six images, tagged <registry>/seatlock/<name>:<GIT_SHA>.
 * - Five Spring services from docker/spring-service.Dockerfile (build args MODULE, PORT, GIT_SHA, VERSION; context =
 *   the repository root), sharing the BuildKit cache mount `seatlock-m2` with the laptop's own builds;
 * - the frontend from frontend/Dockerfile (context frontend/).
 * GIT_SHA and VERSION end up in the OCI labels. One after another: BuildKit's locked Maven cache would serialise
 * them anyway, and memory stays flat. Sets env.CI_IMAGES (comma-separated references).
 * A build that fails on the network (a base image or a dependency download: TLS timeouts, registry 5xx, rate limits;
 * com.seatlock.ci.Downloads.isNetworkError) is tried once more after 20 s; any other failure (a compile error, a
 * failing RUN) fails at once, so a real error does not cost two builds.
 */
def call() {
    ciStep {
        def cfg = seatlockConfig()
        List<String> refs = []
        withEnv(['DOCKER_BUILDKIT=1']) {
            for (Map svc : cfg.services) {
                String ref = ImageTags.ref(cfg.registry, cfg.imagePrefix, svc.name, env.GIT_SHA)
                String common = "--progress=plain --build-arg GIT_SHA=${env.GIT_SHA} --build-arg VERSION=${env.VERSION} -t ${ref}"
                if (svc.module) {
                    build(svc.name as String, "docker build ${common} -f docker/spring-service.Dockerfile " +
                                              "--build-arg MODULE=${svc.module} --build-arg PORT=${svc.port} .")
                } else {
                    build(svc.name as String, "docker build ${common} ${svc.context}")
                }
                refs << ref
            }
        }
        env.CI_IMAGES = refs.join(',')
    }
}

/** One image, with the output kept for the network-error check (bash for pipefail: tee must not hide the exit code) */
private void build(String name, String command) {
    String log = "${pwd(tmp: true)}/docker-build-${name}.log"
    int attempts = 2
    for (int attempt = 1; attempt <= attempts; attempt++) {
        int status = sh(label: "docker build ${name}${attempt > 1 ? " (attempt ${attempt})" : ''}", returnStatus: true,
                        script: "#!/bin/bash\nset -o pipefail\n${command} 2>&1 | tee '${log}'")
        if (status == 0) {
            return
        }
        if (attempt < attempts && Downloads.isNetworkError(readFile(log))) {
            echo "docker build ${name}: failed on the network, trying once more in 20 s"
            sleep(time: 20, unit: 'SECONDS')
        } else {
            error("docker build ${name} failed (exit ${status})")
        }
    }
}
