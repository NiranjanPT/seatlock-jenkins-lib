package vars

import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import teststubs.CauseOfInterruption
import teststubs.FlowInterruptedException
import teststubs.TimeoutStepExecution

import java.time.Instant
import java.time.temporal.ChronoUnit

import static org.junit.jupiter.api.Assertions.assertEquals
import static org.junit.jupiter.api.Assertions.assertNull
import static org.junit.jupiter.api.Assertions.assertSame
import static org.junit.jupiter.api.Assertions.assertThrows
import static org.junit.jupiter.api.Assertions.assertTrue

/**
 * P16 delivery steps: the Trivy and NVD download fallbacks, the ECR push and the prod- tag, the network-only retry of
 * docker build, the ECR tags in the cleanup.
 */
class DeliveryStepsTest extends PipelineTestBase {

    static final String ECR = '969788248493.dkr.ecr.ap-southeast-2.amazonaws.com'

    /** Scripts that fail (a matching substring -> the exception thrown) */
    Map<String, Closure<Exception>> failing = [:]
    /** returnStdout answers by substring */
    Map<String, String> stdout = [:]
    /** returnStatus answers by substring (default 0) */
    Map<String, List<Integer>> statuses = [:]
    Map<String, String> files = [:]

    @BeforeEach
    void setUp() {
        setUpPipeline()
        env.putAll([CI_KIND: 'main', GIT_SHA: '1a2b3c4', IMAGE_TAGS: '1a2b3c4,main-latest',
                    CI_IMAGES: 'localhost:8092/seatlock/gateway:1a2b3c4,localhost:8092/seatlock/frontend:1a2b3c4'])
        helper.registerAllowedMethod('withCredentials', [List, Closure]) { List l, Closure c -> c() }
        helper.registerAllowedMethod('usernamePassword', [Map]) { Map m -> m }
        helper.registerAllowedMethod('string', [Map]) { Map m -> m }
        helper.registerAllowedMethod('withEnv', [List, Closure]) { List l, Closure c -> c() }
        helper.registerAllowedMethod('pwd', [Map]) { Map m -> '/ws@tmp' }
        helper.registerAllowedMethod('sleep', [Map]) { Map m -> null }
        helper.registerAllowedMethod('timeout', [Map, Closure]) { Map m, Closure c -> c() }
        helper.registerAllowedMethod('fileExists', [String]) { String f -> false }
        helper.registerAllowedMethod('writeFile', [Map]) { Map m -> files[m.file] = m.text; null }
        helper.registerAllowedMethod('readFile', [String]) { String f -> files[f] ?: '' }
        helper.registerAllowedMethod('readJSON', [Map]) { Map m ->
            m.text ? new groovy.json.JsonSlurper().parseText(m.text as String) : [Results: []]
        }
        helper.registerAllowedMethod('retry', [Integer, Closure]) { Integer n, Closure body ->
            for (int i = 1; ; i++) {
                try {
                    return body()
                } catch (Exception e) {
                    if (i >= n) {
                        throw e
                    }
                }
            }
        }
        helper.registerAllowedMethod('sh', [Map]) { Map m -> answer(m.script.toString(), m) }
        helper.registerAllowedMethod('sh', [String]) { String s -> answer(s, [:]) }
    }

    private Object answer(String script, Map m) {
        shell << script
        def fail = failing.find { script.contains(it.key) }
        if (fail) {
            throw fail.value()
        }
        if (m.returnStdout) {
            return stdout.find { script.contains(it.key) }?.value ?: ''
        }
        if (m.returnStatus) {
            def s = statuses.find { script.contains(it.key) }
            return s ? (s.value.size() > 1 ? s.value.remove(0) : s.value[0]) : 0
        }
        return null
    }

    private static String trivyMetadata(long hoursAgo) {
        return '{"Version":2,"DownloadedAt":"' + Instant.now().minus(hoursAgo, ChronoUnit.HOURS).toString() + '"}'
    }

    // ------------------------------------------------------------------------------------------------ Trivy DB

    @Test
    void trivyUpdatesTheDatabasesAndScansWithoutWarnings() {
        runStep('trivyScan')
        assertEquals(1, shell.count { it.contains('--download-db-only') })
        assertTrue(shell.any { it.contains('--severity CRITICAL --ignore-unfixed --exit-code 1') })
        assertNull(env.CI_WARNINGS)
    }

    @Test
    void trivyScansWithAFreshCacheWhenTheDownloadKeepsFailing() {
        failing['--download-db-only'] = { new Exception('TLS handshake timeout') }
        stdout['db/metadata.json'] = trivyMetadata(5)            // db and java-db: both 5 h old
        runStep('trivyScan')

        assertEquals(2, shell.count { it.contains('--download-db-only') })   // 2 attempts
        assertEquals(1, callsOf('sleep').size())
        assertTrue(shell.any { it.contains('--severity CRITICAL --ignore-unfixed') })   // the scan still ran
        assertTrue(env.CI_WARNINGS.contains('Trivy DB: the download failed; scanned with the cached copy from 5 h ago'))
    }

    @Test
    void trivyRefusesAStaleCache() {
        failing['--download-db-only'] = { new Exception('TLS handshake timeout') }
        stdout['/db/metadata.json'] = trivyMetadata(5)
        stdout['/java-db/metadata.json'] = trivyMetadata(50)    // the oldest of the two decides
        Exception e = assertThrows(Exception) { runStep('trivyScan') }
        assertTrue(e.message.contains('the cached copy is 50 h old (limit 48 h): refusing to scan'))
        assertTrue(shell.every { !it.contains('--exit-code 1') })
    }

    @Test
    void trivyRefusesWithoutACache() {
        failing['--download-db-only'] = { new Exception('i/o timeout') }
        Exception e = assertThrows(Exception) { runStep('trivyScan') }
        assertTrue(e.message.contains('no cached copy'))
    }

    @Test
    void aTimedOutDownloadIsRetriedButAnAbortedBuildIsNot() {
        failing['--download-db-only'] = { new FlowInterruptedException([new TimeoutStepExecution.ExceededTimeout()]) }
        stdout['db/metadata.json'] = trivyMetadata(1)
        runStep('trivyScan')
        assertEquals(2, shell.count { it.contains('--download-db-only') })

        def abort = new FlowInterruptedException([new CauseOfInterruption.UserInterruption()])
        failing['--download-db-only'] = { abort }
        shell.clear()
        Exception e = assertThrows(Exception) { runStep('trivyScan') }
        assertSame(abort, e)
        assertEquals(1, shell.count { it.contains('--download-db-only') })
    }

    // ------------------------------------------------------------------------------------------------ NVD

    @Test
    void dependencyCheckRecordsASuccessfulUpdate() {
        runStep('owaspScan')
        assertTrue(shell.any { it.contains('date +%s > /cache/dependency-check/.seatlock-updated-at') })
        assertTrue(shell.any { it.contains('dependency-check-maven:aggregate') })
        assertNull(env.CI_WARNINGS)
    }

    @Test
    void dependencyCheckAnalysesTheLastCompleteDatabaseWhenItIsRecent() {
        failing['update-only'] = { new Exception('NVD Returned Status Code: 522') }
        stdout['.seatlock-updated-at'] = String.valueOf((System.currentTimeMillis() / 1000 - 3 * 3600) as long)
        runStep('owaspScan')

        assertEquals(3, shell.count { it.contains('update-only') })
        assertTrue(shell.any { it.contains('aggregate -DdataDirectory=/cache/dependency-check -DautoUpdate=false') })
        assertTrue(env.CI_WARNINGS.contains('NVD data (Dependency-Check): the download failed; scanned with the cached copy from 3 h ago'))
        assertEquals('ok', env.CI_DEPCHECK)
    }

    // ------------------------------------------------------------------------------------------------ ECR

    /** The `docker push <ref>` scripts, in order (bash wrapper and tee stripped) */
    private List<String> pushes() {
        return shell.findAll { it.contains('docker push ') }.collect { (it =~ /docker push (\S+)/)[0][1] as String }
    }

    @Test
    void dockerPushToEcrUsesTheAwsKeysAndKeepsTheNexusOutputs() {
        env.CI_PUSHED = 'nexus-refs'
        stdout['RepoDigests'] = "${ECR}/seatlock/gateway@sha256:abc\n"
        files['/ws@tmp/docker-push.log'] = 'a1: Layer already exists\nb2: Mounted from seatlock/auth-service\nc3: Pushed\n'
        runStep('dockerPush', [registry: 'ecr'])

        String login = shell.find { it.contains('docker login') }
        assertTrue(login.contains('aws ecr get-login-password --region ap-southeast-2 | ' +
                                  "docker login ${ECR} --username AWS --password-stdin"))
        assertEquals(['aws-access-key-id', 'aws-secret-access-key'],
                     callsOf('string').collect { (it.args[0] as Map).credentialsId })
        assertTrue(shell.contains("docker tag localhost:8092/seatlock/gateway:1a2b3c4 ${ECR}/seatlock/gateway:main-latest".toString()))
        // strictly one after another: each image with all its tags, then the next image
        assertEquals(["${ECR}/seatlock/gateway:1a2b3c4", "${ECR}/seatlock/gateway:main-latest",
                      "${ECR}/seatlock/frontend:1a2b3c4", "${ECR}/seatlock/frontend:main-latest"]*.toString(), pushes())
        assertEquals(4, env.CI_PUSHED_ECR.split(',').length)
        assertTrue(env.CI_PUSHED_ECR.split(',').every { it.startsWith("${ECR}/seatlock/") })
        assertEquals('nexus-refs', env.CI_PUSHED)                                 // the Nexus push is not overwritten
        assertTrue(shell.any { it.contains("grep -F '${ECR}/seatlock/gateway@'") }) // this registry's digest only
        assertTrue(shell.any { it.startsWith("docker logout ${ECR}") })
        // what each push had to do, per layer
        List<String> echoes = callsOf('echo').collect { it.args[0].toString() }
        assertTrue(echoes.any { it.contains("docker push ${ECR}/seatlock/gateway:1a2b3c4: 3 layers: 1 already present, " +
                                            '1 mounted from seatlock/auth-service, 1 uploaded') })
    }

    @Test
    void aFlakyPushIsRetriedWithGrowingPausesAndNexusStaysTheDefault() {
        statuses['docker push localhost:8092/seatlock/gateway:1a2b3c4'] = [1, 1, 0]   // 2 failures, then it works
        runStep('dockerPush')

        assertEquals(3, pushes().count { it == 'localhost:8092/seatlock/gateway:1a2b3c4' })
        assertEquals([15, 30], callsOf('sleep').collect { (it.args[0] as Map).time })
        assertTrue(shell.find { it.contains('docker login') }.contains('docker login localhost:8092 --username "$NEXUS_USER"'))
        assertEquals(4, env.CI_PUSHED.split(',').length)
        assertNull(env.CI_PUSHED_ECR)
    }

    @Test
    void aPushThatFailsFiveTimesFailsTheStage() {
        statuses['docker push localhost:8092/seatlock/gateway:1a2b3c4'] = [1, 1, 1, 1, 1]
        Exception e = assertThrows(Exception) { runStep('dockerPush') }
        assertTrue(e.message.contains('docker push localhost:8092/seatlock/gateway:1a2b3c4 failed 5 times'))
        assertEquals(5, pushes().count { it == 'localhost:8092/seatlock/gateway:1a2b3c4' })
        assertEquals([15, 30, 60, 120], callsOf('sleep').collect { (it.args[0] as Map).time })
        assertTrue(pushes().every { it.contains('gateway') })                     // nothing after the failed image
        assertTrue(shell.any { it.startsWith('docker logout localhost:8092') })  // logged out anyway
    }

    @Test
    void anUnknownRegistryIsRefused() {
        Exception e = assertThrows(Exception) { runStep('dockerPush', [registry: 'dockerhub']) }
        assertTrue(e.message.contains("unknown registry 'dockerhub'"))
    }

    @Test
    void ecrPromoteTagsEveryImageWithoutMovingLayers() {
        runStep('ecrPromote')
        List<String> scripts = shell.findAll { it.contains('aws ecr put-image') }
        assertEquals(6, scripts.size())                             // one per service, same script with its own env
        String s = scripts[0]
        assertTrue(s.contains('batch-get-image') && s.contains('--image-tag "$TAG"'))
        assertTrue(s.contains('ImageAlreadyExistsException'))
        List<List<String>> envs = callsOf('withEnv').collect { (it.args[0] as List)*.toString() }
        assertTrue(envs.any { it.contains('REPO=seatlock/booking-service') && it.contains('TAG=prod-1a2b3c4') })
        assertEquals('prod-1a2b3c4 on 6 images', env.CI_ECR_PROD)
    }

    @Test
    void dockerCleanupAlsoRemovesTheEcrTags() {
        env.CI_PUSHED_ECR = "${ECR}/seatlock/gateway:1a2b3c4,${ECR}/seatlock/gateway:main-latest".toString()
        runStep('dockerCleanup')
        String rm = shell.find { it.startsWith('docker image rm') }
        assertTrue(rm.contains('localhost:8092/seatlock/gateway:main-latest'))
        assertTrue(rm.contains("${ECR}/seatlock/gateway:main-latest"))
        assertTrue(shell.every { !it.contains('prune') })
    }

    @Test
    void dockerCleanupRemovesTheEcrTagsOfAFailedPushToo() {
        // build #19: gateway pushed, the next push failed, so CI_PUSHED_ECR was never set
        statuses["docker push ${ECR}/seatlock/frontend:1a2b3c4".toString()] = [1, 1, 1, 1, 1]
        assertThrows(Exception) { runStep('dockerPush', [registry: 'ecr']) }
        assertNull(env.CI_PUSHED_ECR)
        assertTrue(shell.any { it == "docker tag localhost:8092/seatlock/frontend:1a2b3c4 ${ECR}/seatlock/frontend:1a2b3c4".toString() })

        runStep('dockerCleanup')
        String rm = shell.find { it.startsWith('docker image rm') }
        ["${ECR}/seatlock/gateway:1a2b3c4", "${ECR}/seatlock/gateway:main-latest",
         "${ECR}/seatlock/frontend:1a2b3c4", "${ECR}/seatlock/frontend:main-latest",
         'localhost:8092/seatlock/frontend:main-latest'].each { assertTrue(rm.contains(it.toString()), it.toString()) }
    }

    // ------------------------------------------------------------------------------------------------ docker build

    @Test
    void aBuildThatFailedOnTheNetworkIsTriedOnceMore() {
        env.VERSION = '0.1.0-SNAPSHOT'
        statuses['seatlock/gateway:1a2b3c4'] = [1, 0]
        files['/ws@tmp/docker-build-gateway.log'] = 'failed to resolve source metadata for docker.io/library/eclipse-temurin'
        runStep('dockerBuildAll')
        assertEquals(2, shell.count { it.contains('-t localhost:8092/seatlock/gateway:1a2b3c4') })
        assertEquals(1, shell.count { it.contains('-t localhost:8092/seatlock/frontend:1a2b3c4') })
        assertTrue(shell.find { it.contains('seatlock/gateway:1a2b3c4') }.startsWith('#!/bin/bash\nset -o pipefail\n'))
    }

    @Test
    void aBuildThatFailedOnItsOwnIsNotRetried() {
        env.VERSION = '0.1.0-SNAPSHOT'
        statuses['seatlock/gateway:1a2b3c4'] = [1, 0]
        files['/ws@tmp/docker-build-gateway.log'] = '[ERROR] COMPILATION ERROR'
        Exception e = assertThrows(Exception) { runStep('dockerBuildAll') }
        assertTrue(e.message.contains('docker build gateway failed (exit 1)'))
        assertEquals(1, shell.count { it.contains('-t localhost:8092/seatlock/gateway:1a2b3c4') })
    }
}
