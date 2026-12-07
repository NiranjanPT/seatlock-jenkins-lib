package vars

import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

import static org.junit.jupiter.api.Assertions.assertEquals
import static org.junit.jupiter.api.Assertions.assertThrows
import static org.junit.jupiter.api.Assertions.assertTrue

class StepsTest extends PipelineTestBase {

    @BeforeEach
    void setUp() {
        setUpPipeline()
    }

    @Test
    void ciVersionSetsTheBuildFacts() {
        runStep('ciVersion')
        assertEquals('1a2b3c4', env.GIT_SHA)
        assertEquals('0.1.0-SNAPSHOT', env.VERSION)
        assertEquals('main', env.CI_KIND)
        assertEquals('true', env.CI_PUBLISH)
        assertEquals('1a2b3c4,main-latest', env.IMAGE_TAGS)
        assertEquals('0.1.0-SNAPSHOT @ 1a2b3c4', currentBuild.description.toString())
    }

    @Test
    void ciVersionFailsAMismatchedReleaseTagAndNamesTheStage() {
        env.BRANCH_NAME = 'v9.9.9'
        env.TAG_NAME = 'v9.9.9'
        env.STAGE_NAME = 'Checkout & version'
        assertThrows(Exception) { runStep('ciVersion') }
        assertTrue(callsOf('error')[0].args[0].toString().contains('needs version 9.9.9'))
        assertEquals('Checkout & version', env.CI_FAILED_STAGE)
    }

    @Test
    void ciStepRecordsTimeAndOnlyTheFirstFailingStage() {
        env.STAGE_NAME = 'Backend unit tests'
        assertThrows(RuntimeException) { runStep('ciStep', { throw new RuntimeException('boom') }) }
        env.STAGE_NAME = 'Frontend'
        assertThrows(RuntimeException) { runStep('ciStep', { throw new RuntimeException('later') }) }
        assertEquals('Backend unit tests', env.CI_FAILED_STAGE)
        assertTrue(env.CI_TIME_Backend_unit_tests.toString().endsWith('|Backend unit tests'))

        runStep('ciStep', { 'ok' })   // a second step in the same stage adds to its time
        assertEquals(3, env.CI_TIME_Frontend.toString().split('\\|').length)
    }

    @Test
    void dockerBuildAllBuildsSixImagesWithTheirArguments() {
        env.GIT_SHA = '1a2b3c4'
        env.VERSION = '0.1.0-SNAPSHOT'
        runStep('dockerBuildAll')

        List<String> builds = shell.findAll { it.contains('docker build --progress=plain') }
        assertEquals(6, builds.size())
        String booking = builds.find { it.contains('MODULE=booking-service') }
        assertTrue(booking.contains('-f docker/spring-service.Dockerfile'))
        assertTrue(booking.contains('--build-arg PORT=8083'))
        assertTrue(booking.contains('--build-arg GIT_SHA=1a2b3c4'))
        assertTrue(booking.contains('--build-arg VERSION=0.1.0-SNAPSHOT'))
        assertTrue(booking.contains('-t localhost:8092/seatlock/booking-service:1a2b3c4'))
        assertTrue(booking.contains("--build-arg PORT=8083 . 2>&1 | tee '"))     // context = the repository root
        assertTrue(builds.last().contains(' frontend 2>&1 | tee '))
        // JenkinsPipelineUnit's withEnv puts a copy of env back into the binding afterwards: read it from there
        assertEquals(6, binding.getVariable('env').CI_IMAGES.split(',').length)
        assertTrue(shell.every { !it.contains('prune') })
    }

    @Test
    void mavenRunUsesTheNexusSettingsTheCacheAndTestcontainersOverride() {
        def calls = []
        binding.setVariable('docker', [image: { String name ->
            [inside: { String args, Closure body -> calls << [image: name, args: args]; body() }] }])
        runStep('mavenRun', 'verify -DskipUTs')

        assertEquals('maven:3.9.16-eclipse-temurin-25', calls[0].image)
        assertTrue(calls[0].args.contains('--network seatlock-devtools'))
        assertTrue(calls[0].args.contains('--group-add 984'))
        assertTrue(calls[0].args.contains('--add-host host.docker.internal:host-gateway'))
        String mvn = shell.find { it.contains('mvn -B') }
        assertTrue(mvn.contains('maven-wrapper.properties'))   // the agent's Maven must equal the wrapper's
        assertTrue(mvn.contains('mvn -B -ntp -U '))           // a transient download failure must not stay cached
        assertTrue(mvn.contains('-s "$MAVEN_SETTINGS"'))
        assertTrue(mvn.contains('-Dmaven.repo.local=/cache/m2/repository'))
        assertTrue(mvn.contains('-Daether.connector.http.retryHandler.count=5'))     // transient errors are retried
        assertTrue(mvn.contains('-Daether.connector.http.retryHandler.serviceUnavailable=429,502,503,504'))
        assertTrue(mvn.contains('verify -DskipUTs'))
        def withEnv = callsOf('withEnv')[0].args[0] as List
        assertTrue(withEnv.contains('TESTCONTAINERS_HOST_OVERRIDE=host.docker.internal'))
    }

    @Test
    void dockerCleanupRemovesOnlyThisBuildsTagsByName() {
        env.CI_IMAGES = 'localhost:8092/seatlock/gateway:1a2b3c4,localhost:8092/seatlock/frontend:1a2b3c4'
        env.IMAGE_TAGS = '1a2b3c4,main-latest'
        runStep('dockerCleanup')
        String rm = shell.find { it.startsWith('docker image rm') }
        assertTrue(rm.contains('localhost:8092/seatlock/gateway:main-latest'))
        assertTrue(rm.contains('localhost:8092/seatlock/frontend:1a2b3c4'))
        assertTrue(shell.every { !it.contains('prune') })
    }

    @Test
    void slackOnFailureNamesTheStageAndGates() {
        currentBuild.currentResult = 'FAILURE'
        env.CI_KIND = 'branch'
        env.CI_FAILED_STAGE = 'Backend unit tests'
        env.GIT_SHA = '1a2b3c4'
        runStep('notifySlack')
        def sent = callsOf('slackSend')
        assertEquals(1, sent.size())
        Map msg = sent[0].args[0] as Map
        assertEquals('danger', msg.color)
        assertEquals('#seatlock-ci', msg.channel)
        assertTrue(msg.message.contains('Failing stage: *Backend unit tests*'))
        assertTrue(msg.message.contains('`1a2b3c4`'))
    }

    @Test
    void slackStaysQuietForAGreenFeatureBranchButReportsFixed() {
        env.CI_KIND = 'branch'
        runStep('notifySlack')
        assertEquals(0, callsOf('slackSend').size())

        currentBuild.previousBuild = [result: 'FAILURE']
        runStep('notifySlack')
        assertTrue((callsOf('slackSend')[0].args[0] as Map).message.startsWith('*BACK TO NORMAL*'))
    }

    @Test
    void qualityGateExplainsAFailedGateWithoutXtraceAndFails() {
        env.SONAR_KEY_BACKEND = 'seatlock-backend'
        helper.registerAllowedMethod('waitForQualityGate', [Map]) { Map m -> [status: 'ERROR'] }
        helper.registerAllowedMethod('withSonarQubeEnv', [String, Closure]) { String s, Closure c -> c() }
        helper.registerAllowedMethod('readJSON', [Map]) { Map m -> new groovy.json.JsonSlurper().parseText(m.text) }
        reportTaskFiles(['target/sonar/report-task.txt'], 'seatlock-backend')
        List<String> echoed = []
        helper.registerAllowedMethod('echo', [String]) { String s -> echoed << s }
        helper.registerAllowedMethod('sh', [Map]) { Map m ->
            shell << m.script.toString()
            if (m.script.contains('project_status')) {
                return '{"projectStatus":{"status":"ERROR","conditions":[{"status":"ERROR","metricKey":"software_quality_reliability_rating","comparator":"GT","errorThreshold":"1","actualValue":"3"}]}}'
            }
            return '{"total":1,"issues":[{"rule":"java:S2259","component":"seatlock-backend:booking-service/src/main/java/X.java","line":42,"message":"NPE","impacts":[{"severity":"HIGH"}]}]}'
        }

        assertThrows(Exception) { runStep('qualityGate', 'backend') }
        assertEquals('ERROR', binding.getVariable('env').SONAR_GATE_BACKEND)
        String why = echoed.find { it.startsWith('Why the gate failed') }
        assertTrue(why.contains('software_quality_reliability_rating: 3 (fails when GT 1)'))
        assertTrue(why.contains('[HIGH] java:S2259 booking-service/src/main/java/X.java:42 NPE'))
        assertTrue(shell.every { it.startsWith('#!/bin/sh -e') })   // no `sh -x`: the token is never echoed
        assertTrue(callsOf('error')[0].args[0].toString().contains('dashboard?id=seatlock-backend'))
    }

    @Test
    void sonarBackendCompilesInTheSameMavenCallSoTheReactorModulesResolve() {
        env.CI_KIND = 'main'
        env.VERSION = '0.1.0-SNAPSHOT'
        helper.registerAllowedMethod('withSonarQubeEnv', [String, Closure]) { String s, Closure c -> c() }
        runStep('sonarAnalysis', 'backend')

        String mvn = shell.find { it.contains('sonar-maven-plugin:sonar') }
        assertTrue(mvn.contains(' compile org.sonarsource.scanner.maven:sonar-maven-plugin:sonar '))
        assertTrue(mvn.contains('-Dsonar.projectKey=seatlock-backend '))
    }

    /** retry(n) { body } like Jenkins: runs the body until it succeeds, at most n times, then rethrows */
    private void jenkinsRetry() {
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
        helper.registerAllowedMethod('withCredentials', [List, Closure]) { List l, Closure c -> c() }
        helper.registerAllowedMethod('string', [Map]) { Map m -> m }
        helper.registerAllowedMethod('sleep', [Map]) { Map m -> null }
    }

    @Test
    void dependencyCheckRetriesTheNvdUpdateThenAnalysesWithoutUpdating() {
        jenkinsRetry()
        int updates = 0
        helper.registerAllowedMethod('sh', [Map]) { Map m ->
            String script = m.script.toString()
            shell << script
            if (script.contains('update-only') && ++updates == 1) {
                throw new Exception('NVD Returned Status Code: 522')   // the first attempt fails, like build #3
            }
            return m.returnStdout ? '984\n' : null
        }
        runStep('owaspScan')

        List<String> mvn = shell.findAll { it.contains('dependency-check-maven:') }
        assertEquals(3, mvn.size())                                   // update (failed), update, analysis
        assertTrue(mvn[0].contains('update-only -DdataDirectory=/cache/dependency-check'))
        assertTrue(mvn[1].contains('update-only'))
        assertTrue(mvn[2].contains('aggregate -DdataDirectory=/cache/dependency-check -DautoUpdate=false'))
        assertEquals(1, callsOf('sleep').size())                      // a pause before the second attempt only
        assertEquals('ok', binding.getVariable('env').CI_DEPCHECK)
    }

    @Test
    void dependencyCheckFailsWithoutAnalysingWhenNvdStaysDown() {
        jenkinsRetry()
        helper.registerAllowedMethod('sh', [Map]) { Map m ->
            String script = m.script.toString()
            shell << script
            if (script.contains('update-only')) {
                throw new Exception('NVD Returned Status Code: 522')
            }
            return m.returnStdout ? '984\n' : null
        }

        assertThrows(Exception) { runStep('owaspScan') }
        assertEquals(3, shell.findAll { it.contains('update-only') }.size())
        assertTrue(shell.every { !it.contains('dependency-check-maven:aggregate') })   // never a scan on partial data
        assertEquals(null, binding.getVariable('env').CI_DEPCHECK)
        assertEquals('Test stage', binding.getVariable('env').CI_FAILED_STAGE)
    }

    /** findFiles finds `paths`; readProperties returns a report-task.txt for `projectKey` with task id "task-42" */
    private void reportTaskFiles(List<String> paths, String projectKey) {
        helper.registerAllowedMethod('findFiles', [Map]) { Map m -> paths.collect { [path: it] } }
        helper.registerAllowedMethod('readProperties', [Map]) { Map m -> [projectKey: projectKey, ceTaskId: 'task-42'] }
    }

    @Test
    void qualityGateLogsWhichAnalysisItChecks() {
        env.SONAR_KEY_FRONTEND = 'seatlock-frontend'
        reportTaskFiles(['frontend/.scannerwork/report-task.txt'], 'seatlock-frontend')
        helper.registerAllowedMethod('waitForQualityGate', [Map]) { Map m -> [status: 'OK'] }
        List<String> echoed = []
        helper.registerAllowedMethod('echo', [String]) { String s -> echoed << s }

        runStep('qualityGate', 'frontend')

        assertTrue(echoed.contains(
            'Quality gate: project seatlock-frontend, analysis task task-42 (frontend/.scannerwork/report-task.txt)'))
        assertTrue(echoed.contains('SonarQube quality gate (frontend, seatlock-frontend, task task-42): OK'))
        assertEquals('OK', binding.getVariable('env').SONAR_GATE_FRONTEND)
    }

    @Test
    void qualityGateRefusesWhenAnotherAnalysisCouldBeChecked() {
        env.SONAR_KEY_FRONTEND = 'seatlock-frontend'
        helper.registerAllowedMethod('waitForQualityGate', [Map]) { Map m -> [status: 'OK'] }

        // both files present: the Sonar plugin would take whichever it finds first
        reportTaskFiles(['frontend/.scannerwork/report-task.txt', 'target/sonar/report-task.txt'], 'seatlock-frontend')
        def both = assertThrows(Exception) { runStep('qualityGate', 'frontend') }
        assertTrue(both.message.contains('expected exactly frontend/.scannerwork/report-task.txt'))

        // the right file, but written for another project key
        reportTaskFiles(['frontend/.scannerwork/report-task.txt'], 'seatlock-backend')
        def wrongKey = assertThrows(Exception) { runStep('qualityGate', 'frontend') }
        assertTrue(wrongKey.message.contains("is for project 'seatlock-backend', expected 'seatlock-frontend'"))
        assertTrue(callsOf('waitForQualityGate').isEmpty())          // never waited on the wrong analysis
    }

    @Test
    void sonarAnalysisRemovesEarlierReportTaskFilesFirst() {
        env.CI_KIND = 'main'
        env.VERSION = '0.1.0-SNAPSHOT'
        helper.registerAllowedMethod('withSonarQubeEnv', [String, Closure]) { String s, Closure c -> c() }
        helper.registerAllowedMethod('dir', [String, Closure]) { String d, Closure c -> c() }
        runStep('sonarAnalysis', 'frontend')

        int rm = shell.findIndexOf { it == 'rm -f target/sonar/report-task.txt frontend/.scannerwork/report-task.txt' }
        int scan = shell.findIndexOf { it.contains('sonar-scanner ') }
        assertTrue(rm >= 0 && scan > rm)
    }

    @Test
    void publishMavenSkipsUnitTestsAndIntegrationTests() {
        env.VERSION = '0.1.0-SNAPSHOT'
        runStep('publishMaven')

        String mvn = shell.find { it.contains('mvn -B') }
        // Failsafe 3.6.x ignores -DskipTests: without -DskipITs every IT ran again during the deploy
        assertTrue(mvn.contains('deploy -DskipTests -DskipITs '))
        assertTrue(mvn.contains('-DaltSnapshotDeploymentRepository=nexus::http://nexus:8081/repository/maven-snapshots/'))
    }
}
