/**
 * Stage "Publish Maven" (main: snapshots, release tags: releases; see VersionRules): deploys every module to Nexus
 * with the deploy user from the managed settings.xml (server id "nexus"). The unit tests and ITs already passed in this
 * build, on these very classes; deploy only re-packages and uploads. So both are skipped, and it takes two flags:
 * -DskipTests skips Surefire, but Failsafe 3.6.x no longer binds its skipTests parameter to that property (its own
 * docs: "Use -DskipITs"), so without -DskipITs this stage re-ran every IT (builds #5-#7: ~3 min, 3 GiB).
 */
def call() {
    ciStep {
        def cfg = seatlockConfig()
        String repos = "-DaltSnapshotDeploymentRepository=nexus::${cfg.nexusUrl}/repository/maven-snapshots/ " +
                       "-DaltReleaseDeploymentRepository=nexus::${cfg.nexusUrl}/repository/maven-releases/"
        mavenRun("deploy -DskipTests -DskipITs ${repos}", [label: "mvn deploy ${env.VERSION} -> Nexus"])
    }
}
