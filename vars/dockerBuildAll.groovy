import com.seatlock.ci.ImageTags

/**
 * Stage "Docker build": the six images, tagged <registry>/seatlock/<name>:<GIT_SHA>.
 * - Five Spring services from docker/spring-service.Dockerfile (build args MODULE, PORT, GIT_SHA, VERSION; context =
 *   the repository root), sharing the BuildKit cache mount `seatlock-m2` with the laptop's own builds;
 * - the frontend from frontend/Dockerfile (context frontend/).
 * GIT_SHA and VERSION end up in the OCI labels. One after another: BuildKit's locked Maven cache would serialise
 * them anyway, and memory stays flat. Sets env.CI_IMAGES (comma-separated references).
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
                    sh label: "docker build ${svc.name}", script:
                        "docker build ${common} -f docker/spring-service.Dockerfile " +
                        "--build-arg MODULE=${svc.module} --build-arg PORT=${svc.port} ."
                } else {
                    sh label: "docker build ${svc.name}", script: "docker build ${common} ${svc.context}"
                }
                refs << ref
            }
        }
        env.CI_IMAGES = refs.join(',')
    }
}
