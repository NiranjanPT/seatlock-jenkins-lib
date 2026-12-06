package com.seatlock.ci

import org.junit.jupiter.api.Test

import static org.junit.jupiter.api.Assertions.assertEquals
import static org.junit.jupiter.api.Assertions.assertFalse
import static org.junit.jupiter.api.Assertions.assertTrue

/** GitopsBump: when the bump runs, what it writes, which push errors are retried */
class GitopsBumpTest {

    @Test
    void onlyMainBuildsBumpDev() {
        assertTrue(GitopsBump.shouldRun('main'))
        assertFalse(GitopsBump.shouldRun('branch'))
        assertFalse(GitopsBump.shouldRun('tag'))
        assertFalse(GitopsBump.shouldRun(null))
    }

    @Test
    void theBumpWritesOneKeyFromTheEnvironmentAndAConventionalCommit() {
        assertEquals('.global.image.tag = strenv(TAG)', GitopsBump.yqSet('.global.image.tag'))
        String msg = GitopsBump.commitMessage('dev', '1a2b3c4', 'http://localhost:8090/job/seatlock/job/main/12/')
        assertTrue(msg.startsWith('chore(dev): seatlock 1a2b3c4\n\n'))
        assertTrue(msg.contains('http://localhost:8090/job/seatlock/job/main/12/'))
        assertEquals('https://github.com/o/seatlock-gitops/commit/abc1234',
                     GitopsBump.commitUrl('https://github.com/o/seatlock-gitops.git', 'abc1234'))
    }

    @Test
    void onlyAPushRefusedBecauseMainMovedOnIsRetried() {
        assertTrue(GitopsBump.isRejectedPush(' ! [rejected]        HEAD -> main (fetch first)'))
        assertTrue(GitopsBump.isRejectedPush(' ! [rejected]        HEAD -> main (non-fast-forward)'))
        assertFalse(GitopsBump.isRejectedPush('remote: Permission to o/seatlock-gitops.git denied to ci.\nfatal: ... 403'))
        assertFalse(GitopsBump.isRejectedPush('fatal: unable to access ...: Could not resolve host: github.com'))
        assertFalse(GitopsBump.isRejectedPush(null))
    }
}
