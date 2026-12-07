package vars

import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

import static org.junit.jupiter.api.Assertions.assertEquals
import static org.junit.jupiter.api.Assertions.assertNull
import static org.junit.jupiter.api.Assertions.assertThrows
import static org.junit.jupiter.api.Assertions.assertTrue

/** gitopsBump: when it commits, what it writes, how it retries a push */
class GitopsBumpStepTest extends PipelineTestBase {

    /** What `git push` answers, one entry per attempt: [exit status, output] */
    List<List> pushAnswers = []
    /** Exit status of `git diff --quiet` (1 = the file changed) */
    int diffStatus = 1
    Map<String, String> files = [:]

    @BeforeEach
    void setUp() {
        setUpPipeline()
        env.putAll([CI_KIND: 'main', GIT_SHA: '1a2b3c4'])
        helper.registerAllowedMethod('withCredentials', [List, Closure]) { List l, Closure c -> c() }
        helper.registerAllowedMethod('usernamePassword', [Map]) { Map m -> m }
        helper.registerAllowedMethod('withEnv', [List, Closure]) { List l, Closure c -> c() }
        helper.registerAllowedMethod('dir', [String, Closure]) { String d, Closure c -> c() }
        helper.registerAllowedMethod('pwd', [Map]) { Map m -> '/ws@tmp' }
        helper.registerAllowedMethod('writeFile', [Map]) { Map m -> files[m.file] = m.text; null }
        helper.registerAllowedMethod('readFile', [String]) { String f -> files[f] ?: '' }
        helper.registerAllowedMethod('sh', [Map]) { Map m ->
            String script = m.script.toString()
            shell << script
            if (script.startsWith('git diff --quiet')) {
                return diffStatus
            }
            if (script.startsWith('git push')) {
                List answer = pushAnswers.remove(0)
                files['/ws@tmp/gitops-push.log'] = answer[1]
                return answer[0]
            }
            if (m.returnStdout) {
                return script.contains('rev-parse') ? 'abc1234\n' : ''
            }
            return m.returnStatus ? 0 : null
        }
    }

    @Test
    void mainCommitsTheNewTagAndPushes() {
        pushAnswers << [0, '']
        runStep('gitopsBump')

        assertTrue(shell.any { it.contains('git clone --quiet --depth 20 --branch main https://github.com/NiranjanPT/seatlock-gitops.git') })
        assertTrue(shell.contains("yq -e '.global.image.tag' charts/seatlock/values-dev.yaml > /dev/null"))
        assertTrue(shell.contains("yq -i '.global.image.tag = strenv(TAG)' charts/seatlock/values-dev.yaml"))
        assertTrue(shell.any { it.contains("commit --quiet -F '/ws@tmp/gitops-commit-msg' -- charts/seatlock/values-dev.yaml") })
        assertTrue(files['/ws@tmp/gitops-commit-msg'].startsWith('chore(dev): seatlock 1a2b3c4'))
        assertEquals('abc1234', env.CI_GITOPS_COMMIT)
        assertEquals('https://github.com/NiranjanPT/seatlock-gitops/commit/abc1234', env.CI_GITOPS_URL)
        assertTrue(env.CI_GITOPS.contains('dev → `1a2b3c4`'))
        // the credential reaches git only through GIT_ASKPASS: never in a URL or a command
        assertTrue(shell.every { !it.contains('GITOPS_TOKEN') || it.startsWith('chmod') })
        assertTrue(files['/ws@tmp/gitops-askpass.sh'].contains('"$GITOPS_TOKEN"'))
        assertEquals('github-gitops-push', (callsOf('usernamePassword')[0].args[0] as Map).credentialsId)
    }

    @Test
    void prodBumpsValuesAwsAndKeepsTheDevOutputs() {
        pushAnswers << [0, '']
        env.CI_GITOPS = 'dev → `1a2b3c4`: seatlock-gitops <u|0000000>'
        runStep('gitopsBump', [environment: 'prod'])

        assertTrue(shell.contains("yq -i '.global.image.tag = strenv(TAG)' charts/seatlock/values-aws.yaml"))
        assertTrue(files['/ws@tmp/gitops-commit-msg'].startsWith('chore(prod): seatlock 1a2b3c4'))
        assertEquals('abc1234', env.CI_GITOPS_PROD_COMMIT)
        assertEquals('https://github.com/NiranjanPT/seatlock-gitops/commit/abc1234', env.CI_GITOPS_PROD_URL)
        assertTrue(env.CI_GITOPS_PROD.contains('prod → `1a2b3c4`'))
        assertEquals('dev → `1a2b3c4`: seatlock-gitops <u|0000000>', env.CI_GITOPS)   // untouched
        assertNull(env.CI_GITOPS_COMMIT)
    }

    @Test
    void anUnknownEnvironmentIsRefused() {
        Exception e = assertThrows(Exception) { runStep('gitopsBump', [environment: 'staging']) }
        assertTrue(e.message.contains("unknown environment 'staging' (known: dev, prod)"))
        assertTrue(shell.every { !it.contains('git clone') })
    }

    @Test
    void branchBuildsDoNotTouchGitops() {
        env.CI_KIND = 'branch'
        runStep('gitopsBump')
        assertTrue(shell.every { !it.contains('git clone') })
        assertNull(env.CI_GITOPS)
    }

    @Test
    void anUnchangedTagIsNotCommitted() {
        diffStatus = 0
        runStep('gitopsBump')
        assertTrue(shell.every { !it.contains(' commit ') && !it.startsWith('git push') })
        assertTrue(env.CI_GITOPS.contains('nothing to commit'))
        assertNull(env.CI_GITOPS_COMMIT)
    }

    @Test
    void aRejectedPushIsRetriedOnTopOfTheNewMain() {
        pushAnswers << [1, ' ! [rejected]        HEAD -> main (fetch first)'] << [0, '']
        runStep('gitopsBump')

        assertEquals(2, shell.findAll { it.startsWith('git push') }.size())
        assertEquals(1, shell.findAll { it.startsWith('git fetch') && it.contains('git reset --quiet --hard origin/main') }.size())
        assertEquals(2, shell.findAll { it.startsWith('yq -i') }.size())   // re-applied on the new main
        assertEquals('abc1234', env.CI_GITOPS_COMMIT)
    }

    @Test
    void threeRejectedPushesFailTheStage() {
        3.times { pushAnswers << [1, ' ! [rejected]        HEAD -> main (non-fast-forward)'] }
        Exception e = assertThrows(Exception) { runStep('gitopsBump') }
        assertTrue(e.message.contains('git push failed after 3 attempt(s)'))
        assertEquals('Test stage', env.CI_FAILED_STAGE)
    }

    @Test
    void anyOtherPushErrorFailsAtOnce() {
        pushAnswers << [128, 'remote: Permission to NiranjanPT/seatlock-gitops.git denied.\nfatal: ... error: 403']
        Exception e = assertThrows(Exception) { runStep('gitopsBump') }
        assertTrue(e.message.contains('after 1 attempt(s)'))
        assertEquals(1, shell.findAll { it.startsWith('git push') }.size())
    }

    @Test
    void aMissingTagKeyFailsInsteadOfCreatingOne() {
        helper.registerAllowedMethod('sh', [String]) { String s ->
            shell << s
            if (s.startsWith('yq -e')) {
                throw new Exception('script returned exit code 1')
            }
            null
        }
        assertThrows(Exception) { runStep('gitopsBump') }
        assertTrue(shell.every { !it.startsWith('yq -i') })
    }
}
