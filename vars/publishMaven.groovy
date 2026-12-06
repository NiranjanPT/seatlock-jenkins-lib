/**
 * Stage "Publish Maven" (main: snapshots, release tags: releases; see VersionRules): deploys every module to Nexus
 * with the deploy user from the managed settings.xml (server id "nexus"). -DskipTests: the unit tests and ITs already
 * passed in this build, on these very classes; deploy only re-packages and uploads.
 */
def call() {
    ciStep {
        def cfg = seatlockConfig()
        String repos = "-DaltSnapshotDeploymentRepository=nexus::${cfg.nexusUrl}/repository/maven-snapshots/ " +
                       "-DaltReleaseDeploymentRepository=nexus::${cfg.nexusUrl}/repository/maven-releases/"
        mavenRun("deploy -DskipTests ${repos}", [label: "mvn deploy ${env.VERSION} -> Nexus"])
    }
}
