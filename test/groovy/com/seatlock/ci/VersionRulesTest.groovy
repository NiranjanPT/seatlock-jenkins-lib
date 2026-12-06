package com.seatlock.ci

import org.junit.jupiter.api.Test

import static org.junit.jupiter.api.Assertions.assertEquals
import static org.junit.jupiter.api.Assertions.assertFalse
import static org.junit.jupiter.api.Assertions.assertThrows
import static org.junit.jupiter.api.Assertions.assertTrue

class VersionRulesTest {

    @Test
    void mainPublishesSnapshotsWithShaAndMainLatest() {
        Map r = VersionRules.resolve('main', null, '0.1.0-SNAPSHOT', '1a2b3c4')
        assertEquals('main', r.kind)
        assertTrue(r.publish)
        assertEquals(['1a2b3c4', 'main-latest'], r.imageTags)
    }

    @Test
    void mainRefusesAReleaseVersion() {
        def e = assertThrows(IllegalArgumentException) { VersionRules.resolve('main', null, '0.1.0', '1a2b3c4') }
        assertTrue(e.message.contains('-SNAPSHOT'))
    }

    @Test
    void releaseTagMustMatchThePom() {
        Map r = VersionRules.resolve('v0.2.0', 'v0.2.0', '0.2.0', '1a2b3c4')
        assertEquals('tag', r.kind)
        assertTrue(r.publish)
        assertEquals(['1a2b3c4', '0.2.0'], r.imageTags)

        def e = assertThrows(IllegalArgumentException) { VersionRules.resolve('v0.2.0', 'v0.2.0', '0.2.0-SNAPSHOT', '1a2b3c4') }
        assertTrue(e.message.contains('needs version 0.2.0'))
    }

    @Test
    void tagsMustBeSemanticVersions() {
        assertThrows(IllegalArgumentException) { VersionRules.resolve('nightly', 'nightly', '0.1.0', '1a2b3c4') }
    }

    @Test
    void otherBranchesPublishNothing() {
        Map r = VersionRules.resolve('ci/proof-x', null, '0.1.0-SNAPSHOT', '1a2b3c4')
        assertEquals('branch', r.kind)
        assertFalse(r.publish)
        assertEquals(['1a2b3c4'], r.imageTags)
    }

    @Test
    void rejectsAMissingOrOddCommitId() {
        assertThrows(IllegalArgumentException) { VersionRules.resolve('main', null, '0.1.0-SNAPSHOT', '') }
        assertThrows(IllegalArgumentException) { VersionRules.resolve('main', null, '0.1.0-SNAPSHOT', 'HEAD') }
    }
}
