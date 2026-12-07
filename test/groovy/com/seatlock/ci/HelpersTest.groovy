package com.seatlock.ci

import org.junit.jupiter.api.Test

import static org.junit.jupiter.api.Assertions.assertEquals
import static org.junit.jupiter.api.Assertions.assertFalse
import static org.junit.jupiter.api.Assertions.assertThrows
import static org.junit.jupiter.api.Assertions.assertTrue

/** SonarKeys, ImageTags, TrivySummary, CoverageMath, DependencyCheckSummary, StageTimes */
class HelpersTest {

    @Test
    void sonarKeysKeepMainAndSeparateBranches() {
        assertEquals('seatlock-backend', SonarKeys.projectKey('seatlock-backend', 'main', 'main'))
        assertEquals('seatlock-backend', SonarKeys.projectKey('seatlock-backend', 'tag', 'v1.0.0'))
        assertEquals('seatlock-backend-ci-proof-gate_fail.2',
                     SonarKeys.projectKey('seatlock-backend', 'branch', 'ci/proof-gate_fail.2'))
        assertEquals('SeatLock backend (branch ci/x)', SonarKeys.projectName('SeatLock backend', 'branch', 'ci/x'))
        assertEquals('target/sonar/report-task.txt', SonarKeys.reportTaskFile('backend'))
        assertEquals('frontend/.scannerwork/report-task.txt', SonarKeys.reportTaskFile('frontend'))
        assertThrows(IllegalArgumentException) { SonarKeys.reportTaskFile('mobile') }
    }

    @Test
    void imageReferencesKeepTheRegistryPort() {
        String ref = ImageTags.ref('localhost:8092', 'seatlock', 'gateway', '1a2b3c4')
        assertEquals('localhost:8092/seatlock/gateway:1a2b3c4', ref)
        assertEquals('localhost:8092/seatlock/gateway', ImageTags.repository(ref))
        assertEquals('localhost:8092/seatlock/gateway', ImageTags.repository('localhost:8092/seatlock/gateway'))
        assertEquals('gateway', ImageTags.shortName(ref))
        assertEquals(['localhost:8092/seatlock/gateway:1a2b3c4', 'localhost:8092/seatlock/gateway:main-latest'],
                     ImageTags.allRefs([ref], ['1a2b3c4', 'main-latest']))
        assertEquals('969788248493.dkr.ecr.ap-southeast-2.amazonaws.com/seatlock/gateway',
                     ImageTags.inRegistry('localhost:8092/seatlock/gateway', '969788248493.dkr.ecr.ap-southeast-2.amazonaws.com'))
    }

    @Test
    void pushOutputIsSummarisedPerLayer() {
        String out = '''The push refers to repository [123.dkr.ecr.ap-southeast-2.amazonaws.com/seatlock/catalog-service]
5f70bf18a086: Layer already exists
1b2c3d4e5f60: Mounted from seatlock/auth-service
2c3d4e5f6071: Mounted from seatlock/auth-service
3d4e5f607182: Pushed
1a2b3c4: digest: sha256:abc size: 2201'''
        assertEquals('4 layers: 1 already present, 2 mounted from seatlock/auth-service, 1 uploaded', ImageTags.layerSummary(out))
        assertEquals('0 layers: 0 already present, 0 mounted, 0 uploaded', ImageTags.layerSummary(null))
        assertEquals([15, 30, 60, 120], ImageTags.PUSH_PAUSES_SECONDS)
    }

    @Test
    void downloadsRetryOnlyNetworkErrors() {
        assertTrue(Downloads.isNetworkError('ERROR: failed to solve: node:24: failed to resolve source metadata for docker.io/library/node'))
        assertTrue(Downloads.isNetworkError('net/http: TLS handshake timeout'))
        assertTrue(Downloads.isNetworkError('toomanyrequests: You have reached your pull rate limit'))
        assertFalse(Downloads.isNetworkError('[ERROR] COMPILATION ERROR : cannot find symbol'))
        assertFalse(Downloads.isNetworkError(null))
    }

    @Test
    void aCachedDatabaseIsUsableForLessThan48Hours() {
        long now = java.time.Instant.parse('2026-12-07T12:00:00Z').toEpochMilli()
        assertEquals(5L, Downloads.ageHours('2026-12-07T06:30:12.123456789Z', now))   // Trivy writes nanoseconds
        assertEquals(null, Downloads.ageHours('', now))
        assertEquals(null, Downloads.ageHours('yesterday', now))
        assertEquals(30L, Downloads.ageHoursFromEpochSeconds(String.valueOf((now / 1000 - 30 * 3600) as long) + '\n', now))
        assertEquals(null, Downloads.ageHoursFromEpochSeconds('', now))

        Map fresh = Downloads.fallback('Trivy DB', 47L)
        assertTrue(fresh.usable as boolean)
        assertTrue((fresh.warning as String).contains('cached copy from 47 h ago'))
        Map stale = Downloads.fallback('Trivy DB', 48L)
        assertFalse(stale.usable as boolean)
        assertTrue((stale.error as String).contains('48 h old'))
        Map none = Downloads.fallback('Trivy DB', null)
        assertFalse(none.usable as boolean)
        assertTrue((none.error as String).contains('no cached copy'))
        assertFalse(Downloads.fallback('Trivy DB', -1L).usable as boolean)   // a clock in the future is not trusted
    }

    @Test
    void slackShowsWarnings() {
        String text = SlackMessage.text([result: 'SUCCESS', job: 'seatlock/main', branch: 'main', number: '9', url: 'u',
                                         sha: '1a2b3c4', version: 'v', duration: '1 min', warnings: 'a\nb'])
        assertTrue(text.contains(':warning: a · b'))
    }

    @Test
    void trivyGateFailsOnlyOnFixableCritical() {
        Map report = [Results: [
            [Vulnerabilities: [
                [Severity: 'CRITICAL', FixedVersion: ''],
                [Severity: 'HIGH', FixedVersion: '1.2.3'],
                [Severity: 'HIGH'],
            ]],
            [Target: 'no vulnerabilities'],
        ]]
        Map c = TrivySummary.count('gateway', report)
        assertEquals([image: 'gateway', critical: 1, criticalFixable: 0, high: 2, highFixable: 1], c)
        assertFalse(TrivySummary.failsGate(c))

        report.Results[0].Vulnerabilities << [Severity: 'CRITICAL', FixedVersion: '2.0.1']
        assertTrue(TrivySummary.failsGate(TrivySummary.count('gateway', report)))
        assertTrue(TrivySummary.markdown([c]).contains('| gateway | 1 (0) | 2 (1) | pass |'))
    }

    @Test
    void coverageFromReportFiles() {
        String module = '''<?xml version="1.0"?><report name="x"><package name="a">
            <counter type="LINE" missed="5" covered="5"/></package>
            <counter type="INSTRUCTION" missed="1" covered="9"/><counter type="LINE" missed="10" covered="90"/></report>'''
        assertEquals([10, 90], CoverageMath.jacocoLines(module))
        assertEquals('92.5', CoverageMath.jacocoPercent([module, '<counter type="LINE" missed="5" covered="95"/>']))
        assertEquals('92.7', CoverageMath.coberturaPercent('<coverage lines-valid="10" line-rate="0.9271" branch-rate="0.8">'))
        assertThrows(IllegalArgumentException) { CoverageMath.jacocoLines('<report/>') }
    }

    @Test
    void dependencyCheckCountsDistinctCvesPerSeverity() {
        Map report = [dependencies: [
            [fileName: 'a.jar', vulnerabilities: [[name: 'CVE-1', severity: 'HIGH'], [name: 'CVE-2', severity: 'CRITICAL']]],
            [fileName: 'b.jar', vulnerabilities: [[name: 'CVE-1', severity: 'HIGH'], [name: 'CVE-3', severity: 'moderate']]],
            [fileName: 'c.jar'],
        ]]
        Map c = DependencyCheckSummary.count(report)
        assertEquals([critical: 1, high: 1, medium: 1, low: 0, vulnerable: 2, scanned: 3], c)
        assertEquals('1 critical, 1 high, 1 medium, 0 low (distinct CVEs; 2 of 3 dependencies vulnerable)',
                     DependencyCheckSummary.line(c))
    }

    @Test
    void dependencyCheckFlagsAReportFromAFailedStage() {
        Map c = DependencyCheckSummary.count([dependencies: [[fileName: 'a.jar'], [fileName: 'b.jar']]])
        assertEquals('stage FAILED, counts not trustworthy: 0 critical, 0 high, 0 medium, 0 low ' +
                     '(distinct CVEs; 0 of 2 dependencies vulnerable)', DependencyCheckSummary.line(c, false))
    }

    @Test
    void stageTimesInStartOrder() {
        Map env = [CI_TIME_Frontend          : '2000|90000|Frontend',
                   CI_TIME_Checkout___version: '1000|4000|Checkout & version',
                   OTHER                     : 'x']
        List<Map> stages = StageTimes.fromEnv(env)
        assertEquals(['Checkout & version', 'Frontend'], stages*.name)
        assertEquals('4 s', StageTimes.format(stages[0].millis))
        assertEquals('1 min 30 s', StageTimes.format(stages[1].millis))
    }

    @Test
    void slackRules() {
        assertTrue(SlackMessage.shouldSend('FAILURE', 'SUCCESS', 'branch'))
        assertTrue(SlackMessage.shouldSend('UNSTABLE', null, 'branch'))
        assertTrue(SlackMessage.shouldSend('SUCCESS', 'FAILURE', 'branch'))   // fixed
        assertTrue(SlackMessage.shouldSend('SUCCESS', 'SUCCESS', 'main'))
        assertTrue(SlackMessage.shouldSend('SUCCESS', null, 'tag'))
        assertFalse(SlackMessage.shouldSend('SUCCESS', 'SUCCESS', 'branch'))
        assertFalse(SlackMessage.shouldSend('SUCCESS', null, 'branch'))
        assertFalse(SlackMessage.shouldSend('ABORTED', 'SUCCESS', 'main'))
        assertEquals('danger', SlackMessage.color('FAILURE'))
        assertEquals('warning', SlackMessage.color('UNSTABLE'))
        assertEquals('good', SlackMessage.color('SUCCESS'))
    }

    @Test
    void slackTextNamesTheFailingStageAndTheGates() {
        String t = SlackMessage.text([result: 'FAILURE', previousResult: 'SUCCESS', job: 'seatlock/main', branch: 'main',
                                      number: '7', url: 'http://localhost:8090/job/seatlock/job/main/7/', sha: '1a2b3c4',
                                      version: '0.1.0-SNAPSHOT', duration: '9 min', failedStage: 'Sonar backend',
                                      gateBackend: 'ERROR', gateFrontend: null, images: []])
        assertTrue(t.startsWith('*FAILURE*: seatlock/main #7'))
        assertTrue(t.contains('Failing stage: *Sonar backend*'))
        assertTrue(t.contains('Quality gates: backend ERROR · frontend not reached'))
        assertTrue(t.contains('<http://localhost:8090/job/seatlock/job/main/7/|Open the build>'))

        String fixed = SlackMessage.text([result: 'SUCCESS', previousResult: 'FAILURE', job: 'j', branch: 'b', number: '8',
                                          url: 'u', sha: 's', version: 'v', duration: 'd', gateBackend: 'OK',
                                          gateFrontend: 'OK', images: ['r/x:main-latest']])
        assertTrue(fixed.startsWith('*BACK TO NORMAL*'))
        assertFalse(fixed.contains('Failing stage'))
        assertTrue(fixed.contains('Images: r/x:main-latest'))
    }

    @Test
    void slackShowsTheGitopsCommitWhenThereIsOne() {
        Map base = [result: 'SUCCESS', previousResult: 'SUCCESS', job: 'seatlock/main', branch: 'main', number: '12',
                    url: 'http://j/12/', sha: '1a2b3c4', version: '0.1.0-SNAPSHOT', duration: '9 min']
        assertFalse(SlackMessage.text(base).contains('Deploy:'))
        String text = SlackMessage.text(base + [gitops: 'dev → `1a2b3c4`: seatlock-gitops <https://g/commit/abc1234|abc1234>'])
        assertTrue(text.contains('Deploy: dev → `1a2b3c4`: seatlock-gitops <https://g/commit/abc1234|abc1234>'))
    }
}
