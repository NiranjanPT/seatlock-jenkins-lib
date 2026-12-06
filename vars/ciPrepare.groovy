/**
 * Stage "Checkout & version" (second half): the cache volumes, owned by uid 1000 (the agent containers run as the
 * jenkins user), and the self-built MinIO image the catalog ITs need (CLAUDE.md decision 8), built only if missing.
 */
def call() {
    ciStep {
        def cfg = seatlockConfig()
        def vols = cfg.volumes
        for (String vol : vols.values()) {
            sh label: "volume ${vol}", script: "docker volume inspect ${vol} >/dev/null 2>&1 || docker volume create ${vol} >/dev/null"
        }
        // chown only the volume roots (cheap, idempotent); the Trivy volumes are used as root inside Trivy's container
        sh label: 'cache volume ownership', script: """
            docker run --rm --network none -u 0 --entrypoint chown \
              -v ${vols.m2}:/v/m2 -v ${vols.npm}:/v/npm -v ${vols.dependencyCheck}:/v/dc \
              ${cfg.images.maven} 1000:1000 /v/m2 /v/npm /v/dc
        """
        sh label: "${cfg.minioImage} (decision 8)", script: """
            if docker image inspect ${cfg.minioImage} >/dev/null 2>&1; then
              echo "${cfg.minioImage} present"
            else
              docker build -t ${cfg.minioImage} infra/minio
            fi
        """
    }
}
