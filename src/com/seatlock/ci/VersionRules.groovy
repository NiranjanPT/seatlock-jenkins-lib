package com.seatlock.ci

import com.cloudbees.groovy.cps.NonCPS

/**
 * What a build may do, decided from the branch/tag and the POM version. Pure logic (no Jenkins API), unit-tested.
 *
 * - main:      the version must be a -SNAPSHOT; Maven snapshots and images are published; images get :<sha> and
 *              :main-latest.
 * - tag vX.Y.Z: a release. The POM version must be exactly X.Y.Z (no -SNAPSHOT); Maven releases and images are
 *              published; images get :<sha> and :X.Y.Z.
 * - any other branch: build, test, analyse and scan only; nothing is published; images get :<sha> and are removed
 *              from the local daemon after the scan.
 */
class VersionRules implements Serializable {

    static final String MAIN = 'main'

    /**
     * @return [kind: 'main'|'tag'|'branch', publish: boolean, imageTags: [String]]
     * @throws IllegalArgumentException when the combination is not allowed (the pipeline fails with this message)
     */
    @NonCPS
    static Map resolve(String branch, String tag, String version, String sha) {
        if (!sha || !(sha ==~ /[0-9a-f]{7,40}/)) {
            throw new IllegalArgumentException("Not a git commit id: '${sha}'")
        }
        if (!version) {
            throw new IllegalArgumentException('No version in pom.xml')
        }
        if (tag) {
            if (!(tag ==~ /v\d+\.\d+\.\d+/)) {
                throw new IllegalArgumentException("Release tags must look like v1.2.3, got '${tag}'")
            }
            String release = tag.substring(1)
            if (version != release) {
                throw new IllegalArgumentException(
                        "Tag ${tag} needs version ${release} in pom.xml, found ${version} (set it, commit, tag again)")
            }
            return [kind: 'tag', publish: true, imageTags: [sha, release]]
        }
        if (branch == MAIN) {
            if (!version.endsWith('-SNAPSHOT')) {
                throw new IllegalArgumentException(
                        "main must build a -SNAPSHOT version, found ${version}: releases are built from a tag v${version}")
            }
            return [kind: 'main', publish: true, imageTags: [sha, 'main-latest']]
        }
        return [kind: 'branch', publish: false, imageTags: [sha]]
    }
}
