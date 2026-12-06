/**
 * The single source of truth for the SeatLock pipeline: pinned tool images, the Docker network and cache volumes,
 * the registry, Jenkins IDs and the list of images. Every other step reads its settings from here.
 *
 *   def cfg = seatlockConfig()
 */
def call() {
    return [
        images: [
            // Build agents, pinned to exact releases (checked 6 Dec 2026)
            maven       : 'maven:3.9.16-eclipse-temurin-25',
            node        : 'node:24.23.0-alpine3.25',
            sonarScanner: 'sonarsource/sonar-scanner-cli:12.5.0.4351_8.5.0',
            // Pinned by digest: after the March 2026 Trivy supply-chain incident a tag alone is not trusted
            trivy       : 'aquasec/trivy:0.76.2@sha256:8f6bb947dbc528902e11f2f5be52f7b519f6a39d5d148f41166f2040499768fb',
            // gitopsBump edits values-<env>.yaml with it (checked 6 Dec 2026)
            yq          : 'mikefarah/yq:4.54.3@sha256:7834187596ad56fd5a81436114e0b0b9dd54c91bb43946d1f7145b2be5f9c3d2',
        ],
        // The GitOps repository ArgoCD watches; gitopsBump commits the new image tag there (main builds only)
        gitops: [
            repo        : 'https://github.com/NiranjanPT/seatlock-gitops.git',
            branch      : 'main',
            environment : 'dev',
            valuesFile  : 'charts/seatlock/values-dev.yaml',
            tagKey      : '.global.image.tag',
            // A fine-grained token for seatlock-gitops only (Contents read+write): least privilege, the token that can
            // change what runs in the cluster cannot touch the application repositories
            credentials : 'github-gitops-push',
            authorName  : 'SeatLock CI',
            authorEmail : 'ci@seatlock.local',
            pushAttempts: 3,
        ],
        // The manual prod approval (prodApproval): who may answer and how long a build waits (without an executor)
        approval: [
            submitters    : 'niranjan03',
            timeoutMinutes: 15,
        ],
        // The dev tools' network (devtools/docker-compose.yml): agents reach nexus:8081 and sonarqube:9000 on it
        network: 'seatlock-devtools',
        // Named volumes for the caches; they survive builds (cleanWs never touches them) and are never pruned
        volumes: [
            m2             : 'seatlock-ci-m2',
            npm            : 'seatlock-ci-npm',
            trivyCache     : 'seatlock-ci-trivy',
            trivyScan      : 'seatlock-ci-trivy-scan',
            dependencyCheck: 'seatlock-ci-dependency-check',
        ],
        // Nexus' Docker connector, as the host's Docker daemon sees it (published on 127.0.0.1:8092)
        registry       : 'localhost:8092',
        imagePrefix    : 'seatlock',
        nexusUrl       : 'http://nexus:8081',
        mavenSettingsId: 'seatlock-maven-settings',
        sonarServer    : 'sonar',
        credentials    : [nexus: 'nexus-deploy', nvd: 'nvd-api-key'],
        slackChannel   : '#seatlock-ci',
        // Built from infra/minio before the ITs if missing (CLAUDE.md decision 8: upstream images are not pullable)
        minioImage     : 'seatlock/minio:2025-10-15',
        // The six images: five from docker/spring-service.Dockerfile (module + port), the frontend from its own context
        services: [
            [name: 'gateway',              module: 'gateway',              port: 8080],
            [name: 'auth-service',         module: 'auth-service',         port: 8081],
            [name: 'catalog-service',      module: 'catalog-service',      port: 8082],
            [name: 'booking-service',      module: 'booking-service',      port: 8083],
            [name: 'notification-service', module: 'notification-service', port: 8084],
            [name: 'frontend',             context: 'frontend'],
        ],
    ]
}
