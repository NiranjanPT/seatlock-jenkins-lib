/**
 * Stage "Frontend" (in parallel with the backend unit tests: it only writes under frontend/): install exactly the
 * lock file, lint, format check, type check, tests with coverage (lcov for Sonar, Cobertura + JUnit for Jenkins),
 * production build, and npm audit of the production dependencies (Trivy cannot see them inside the nginx image).
 */
def call() {
    ciStep {
        def cfg = seatlockConfig()
        docker.image(cfg.images.node).inside("-v ${cfg.volumes.npm}:/cache/npm") {
            dir('frontend') {
                withEnv(['npm_config_cache=/cache/npm', 'CI=true']) {
                    // More patient than npm's defaults (2 retries, 10-60 s): the registry was slow on some days
                    sh label: 'npm ci', script: 'npm ci --no-audit --no-fund --fetch-retries=4 ' +
                                                '--fetch-retry-mintimeout=20000 --fetch-retry-maxtimeout=120000'
                    sh label: 'lint (ESLint)', script: 'npm run lint'
                    sh label: 'format:check (Prettier)', script: 'npm run format:check'
                    sh label: 'typecheck (tsc)', script: 'npm run typecheck'
                    sh label: 'test (Vitest + coverage)', script: 'npm test'
                    sh label: 'build (Vite)', script: 'npm run build'
                    sh label: 'npm audit (production, critical)', script: 'npm audit --omit=dev --audit-level=critical'
                }
            }
        }
    }
}
