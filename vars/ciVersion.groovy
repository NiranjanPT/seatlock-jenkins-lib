import com.seatlock.ci.VersionRules

/**
 * Stage "Checkout & version": GIT_SHA (7 characters), VERSION (from pom.xml) and what this build may publish
 * (com.seatlock.ci.VersionRules). Sets env.GIT_SHA, env.VERSION, env.CI_KIND (main|tag|branch), env.CI_PUBLISH
 * ('true'|'false') and env.IMAGE_TAGS (comma-separated). Fails the build on a forbidden combination
 * (main without -SNAPSHOT, a tag that does not match the POM).
 */
def call() {
    ciStep {
        env.GIT_SHA = sh(script: 'git rev-parse --short=7 HEAD', returnStdout: true).trim()
        env.VERSION = readMavenPom(file: 'pom.xml').version
        Map rules
        try {
            rules = VersionRules.resolve(env.BRANCH_NAME, env.TAG_NAME, env.VERSION, env.GIT_SHA)
        } catch (IllegalArgumentException e) {
            error(e.message)
        }
        env.CI_KIND = rules.kind
        env.CI_PUBLISH = rules.publish ? 'true' : 'false'
        env.IMAGE_TAGS = rules.imageTags.join(',')
        currentBuild.description = "${env.VERSION} @ ${env.GIT_SHA}"
        echo "Version ${env.VERSION}, commit ${env.GIT_SHA}, ${env.CI_KIND} build: " +
             "publish=${env.CI_PUBLISH}, image tags ${env.IMAGE_TAGS}"
    }
}
