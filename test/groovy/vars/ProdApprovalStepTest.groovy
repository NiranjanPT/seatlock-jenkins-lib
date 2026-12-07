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

/** prodApproval: approved (deploys prod), rejected, no answer, aborted; always recorded */
class ProdApprovalStepTest extends PipelineTestBase {

    /** Executors taken (node {}); a script containing this substring fails */
    int nodes = 0
    String failingScript = null
    Map<String, String> files = [:]

    @BeforeEach
    void setUp() {
        setUpPipeline()
        env.putAll([CI_KIND: 'main', GIT_SHA: '1a2b3c4'])
        // The real ecrPromote and gitopsBump run (their details: DeliveryStepsTest, GitopsBumpStepTest); only the
        // Jenkins steps underneath are stand-ins
        helper.registerAllowedMethod('node', [Closure]) { Closure c -> nodes++; c() }
        helper.registerAllowedMethod('withCredentials', [List, Closure]) { List l, Closure c -> c() }
        helper.registerAllowedMethod('usernamePassword', [Map]) { Map m -> m }
        helper.registerAllowedMethod('string', [Map]) { Map m -> m }
        helper.registerAllowedMethod('withEnv', [List, Closure]) { List l, Closure c -> c() }
        helper.registerAllowedMethod('dir', [String, Closure]) { String d, Closure c -> c() }
        helper.registerAllowedMethod('pwd', [Map]) { Map m -> '/ws@tmp' }
        helper.registerAllowedMethod('writeFile', [Map]) { Map m -> files[m.file] = m.text; null }
        helper.registerAllowedMethod('readFile', [String]) { String f -> files[f] ?: '' }
        helper.registerAllowedMethod('sh', [Map]) { Map m ->
            String script = m.script.toString()
            shell << script
            if (failingScript && script.contains(failingScript)) {
                throw new Exception("script returned exit code 1: ${failingScript}")
            }
            if (script.startsWith('git diff --quiet')) {
                return 1                                            // the values file changed
            }
            if (m.returnStdout) {
                return script.contains('rev-parse') ? 'abc1234\n' : ''
            }
            return m.returnStatus ? 0 : null
        }
    }

    private int firstIndex(String fragment) {
        return shell.findIndexOf { it.contains(fragment) }
    }

    private void approval(Closure answer) {
        helper.registerAllowedMethod('timeout', [Map, Closure]) { Map m, Closure c -> c() }
        helper.registerAllowedMethod('input', [Map]) { Map m -> answer(m) }
    }

    private List<String> slackTexts() {
        return callsOf('slackSend').collect { (it.args[0] as Map).message as String }
    }

    @Test
    void anApprovalIsRecordedAndDeploysProd() {
        Map asked = null
        approval { Map m -> asked = m; 'niranjan03' }
        runStep('prodApproval')

        assertEquals('Promote 1a2b3c4 to prod?', asked.message.toString())
        assertEquals('niranjan03', asked.submitter)
        assertEquals('approved by niranjan03', env.CI_PROD_APPROVAL)
        assertTrue(currentBuild.description.contains('prod: approved by niranjan03'))
        assertEquals(15, (callsOf('timeout')[0].args[0] as Map).time)
        // an executor only after the answer: first the ECR tag for all 6 images, then the commit to values-aws.yaml
        assertEquals(1, nodes)
        assertEquals(6, shell.count { it.contains('aws ecr put-image') })
        assertTrue(firstIndex('aws ecr put-image') < firstIndex("yq -i '.global.image.tag = strenv(TAG)' charts/seatlock/values-aws.yaml"))
        assertTrue(files['/ws@tmp/gitops-commit-msg'].startsWith('chore(prod): seatlock 1a2b3c4'))
        assertEquals('prod-1a2b3c4 on 6 images', env.CI_ECR_PROD)
        List<String> texts = slackTexts()
        assertEquals(2, texts.size())
        assertTrue(texts[0].contains('waits 15 min'))
        assertTrue(texts[1].contains('approved by niranjan03') && texts[1].contains('Deployed: prod → `1a2b3c4`: seatlock-gitops'))
    }

    @Test
    void aFailedDeployAfterAnApprovalFailsTheBuildAndSaysSo() {
        approval { Map m -> 'niranjan03' }
        failingScript = 'aws ecr put-image'                      // e.g. the image never reached ECR
        Exception e = assertThrows(Exception) { runStep('prodApproval') }
        assertTrue(e.message.contains('aws ecr put-image'))
        assertTrue(shell.every { !it.contains('values-aws.yaml') })   // no commit for an image prod could not pull
        List<String> texts = slackTexts()
        assertTrue(texts.last().startsWith('*Prod deploy FAILED*'))
    }

    @Test
    void aRejectionIsRecordedWithWhoAndTheBuildStaysGreen() {
        approval { Map m -> throw new FlowInterruptedException([new Rejection()]) }
        runStep('prodApproval')
        assertEquals('rejected by niranjan03', env.CI_PROD_APPROVAL)
        assertEquals(0, nodes)
        assertTrue(shell.isEmpty())
        assertTrue(slackTexts()[1].contains('Nothing deployed'))
    }

    @Test
    void noAnswerWithinTheTimeoutIsNotAnApproval() {
        approval { Map m -> throw new FlowInterruptedException([new TimeoutStepExecution.ExceededTimeout()]) }
        runStep('prodApproval')
        assertEquals('timed out', env.CI_PROD_APPROVAL)
        assertTrue(slackTexts()[1].contains('not approved (no decision within 15 min)'))
        assertEquals(0, nodes)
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
