package com.seatlock.ci

import org.junit.jupiter.api.Test

import static org.junit.jupiter.api.Assertions.assertEquals
import static org.junit.jupiter.api.Assertions.assertFalse
import static org.junit.jupiter.api.Assertions.assertTrue

/** ProdApproval: the outcome of the input step and the messages about it */
class ProdApprovalTest {

    @Test
    void approvalOutcomeComesFromTheInterruptionsCauses() {
        assertEquals(ProdApproval.TIMEOUT,
                     ProdApproval.outcome(['org.jenkinsci.plugins.workflow.steps.TimeoutStepExecution$ExceededTimeout']))
        assertEquals(ProdApproval.REJECTED,
                     ProdApproval.outcome(['org.jenkinsci.plugins.workflow.support.steps.input.Rejection']))
        assertEquals(ProdApproval.ABORTED, ProdApproval.outcome(['jenkins.model.CauseOfInterruption$UserInterruption']))
        assertEquals(ProdApproval.ABORTED, ProdApproval.outcome([]))
    }

    @Test
    void approvalMessagesSayWhatWasDeployed() {
        String waiting = ProdApproval.waitingText('seatlock/main', '12', '1a2b3c4', 'http://j/job/seatlock/job/main/12/', 15)
        assertTrue(waiting.contains('waits 15 min'))
        assertTrue(waiting.contains('<http://j/job/seatlock/job/main/12/input/|Approve or reject>'))
        String timedOut = ProdApproval.resultText('seatlock/main', '12', '1a2b3c4', ProdApproval.TIMEOUT, 15, null)
        assertTrue(timedOut.contains('not approved (no decision within 15 min)'))
        assertTrue(timedOut.contains('Nothing deployed: prod stays on its current version.'))
        String approved = ProdApproval.resultText('seatlock/main', '12', '1a2b3c4', 'approved by niranjan03', 15,
                                                  'prod → `1a2b3c4`: seatlock-gitops <u|abc1234>')
        assertTrue(approved.contains('`1a2b3c4`) approved by niranjan03.'))
        assertTrue(approved.contains('Deployed: prod → `1a2b3c4`'))
        assertFalse(approved.contains('Nothing deployed'))
        String failed = ProdApproval.deployFailedText('seatlock/main', '12', '1a2b3c4', 'approved by niranjan03', 'boom')
        assertTrue(failed.startsWith('*Prod deploy FAILED*') && failed.contains('boom'))
    }
}
