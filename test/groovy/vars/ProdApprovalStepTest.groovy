package vars

import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import teststubs.CauseOfInterruption
import teststubs.FlowInterruptedException
import teststubs.Rejection
import teststubs.TimeoutStepExecution

import static org.junit.jupiter.api.Assertions.assertEquals
import static org.junit.jupiter.api.Assertions.assertNull
import static org.junit.jupiter.api.Assertions.assertSame
import static org.junit.jupiter.api.Assertions.assertThrows
import static org.junit.jupiter.api.Assertions.assertTrue

/** prodApproval: approved, rejected, no answer, aborted; always recorded, never a deployment before P16 */
class ProdApprovalStepTest extends PipelineTestBase {

    @BeforeEach
    void setUp() {
        setUpPipeline()
        env.putAll([CI_KIND: 'main', GIT_SHA: '1a2b3c4'])
    }


    private void approval(Closure answer) {
        helper.registerAllowedMethod('timeout', [Map, Closure]) { Map m, Closure c -> c() }
        helper.registerAllowedMethod('input', [Map]) { Map m -> answer(m) }
    }

    private List<String> slackTexts() {
        return callsOf('slackSend').collect { (it.args[0] as Map).message as String }
    }

    @Test
    void anApprovalIsRecordedAndDeploysNothing() {
        Map asked = null
        approval { Map m -> asked = m; 'niranjan03' }
        runStep('prodApproval')

        assertEquals('Promote 1a2b3c4 to prod?', asked.message.toString())
        assertEquals('niranjan03', asked.submitter)
        assertEquals('approved by niranjan03', env.CI_PROD_APPROVAL)
        assertTrue(currentBuild.description.contains('prod: approved by niranjan03'))
        assertEquals(15, (callsOf('timeout')[0].args[0] as Map).time)
        List<String> texts = slackTexts()
        assertEquals(2, texts.size())
        assertTrue(texts[0].contains('waits 15 min'))
        assertTrue(texts[1].contains('approved by niranjan03') && texts[1].contains('Nothing deployed'))
    }

    @Test
    void aRejectionIsRecordedWithWhoAndTheBuildStaysGreen() {
        approval { Map m -> throw new FlowInterruptedException([new Rejection()]) }
        runStep('prodApproval')
        assertEquals('rejected by niranjan03', env.CI_PROD_APPROVAL)
    }

    @Test
    void noAnswerWithinTheTimeoutIsNotAnApproval() {
        approval { Map m -> throw new FlowInterruptedException([new TimeoutStepExecution.ExceededTimeout()]) }
        runStep('prodApproval')
        assertEquals('timed out', env.CI_PROD_APPROVAL)
        assertTrue(slackTexts()[1].contains('not approved (no decision within 15 min)'))
    }

    @Test
    void anAbortedBuildStaysAborted() {
        def abort = new FlowInterruptedException([new CauseOfInterruption.UserInterruption()])
        approval { Map m -> throw abort }
        Exception e = assertThrows(Exception) { runStep('prodApproval') }
        assertSame(abort, e)
        assertNull(env.CI_PROD_APPROVAL)
    }

    @Test
    void onlyMainIsPromoted() {
        env.CI_KIND = 'branch'
        approval { Map m -> throw new IllegalStateException('must not ask') }
        runStep('prodApproval')
        assertEquals(0, callsOf('input').size())
        assertEquals(0, callsOf('slackSend').size())
    }

    @Test
    void anyOtherErrorIsNotMistakenForAnAnswer() {
        approval { Map m -> throw new IllegalStateException('boom') }
        assertThrows(IllegalStateException) { runStep('prodApproval') }
        assertNull(env.CI_PROD_APPROVAL)
    }
}
