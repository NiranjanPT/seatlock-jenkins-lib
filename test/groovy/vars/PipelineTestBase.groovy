package vars

import com.lesfurets.jenkins.unit.BasePipelineTest

import static com.lesfurets.jenkins.unit.global.lib.LibraryConfiguration.library
import static com.lesfurets.jenkins.unit.global.lib.ProjectSource.projectSource

/**
 * JenkinsPipelineUnit setup shared by the vars/ tests: the library is loaded from this working copy (implicit, so every
 * vars/ step is callable), pipeline steps are mocked, every `sh` script is recorded.
 */
abstract class PipelineTestBase extends BasePipelineTest {

    /** env with the extra methods the steps use on Jenkins' EnvActionImpl */
    static class EnvStub extends LinkedHashMap<String, Object> {
        Map getEnvironment() { return this }
        Object getProperty(String name) { return get(name) }
        void setProperty(String name, Object value) { put(name, value) }
    }

    EnvStub env = new EnvStub()
    List<String> shell = []
    Map<String, Object> currentBuild = [currentResult: 'SUCCESS', durationString: '3 min 2 sec and counting',
                                        previousBuild: [result: 'SUCCESS']]

    void setUpPipeline() {
        super.setUp()
        helper.registerSharedLibrary(library().name('seatlock-lib')
            .defaultVersion('<notNeeded>').allowOverride(true).implicit(true)
            .targetPath('<notNeeded>').retriever(projectSource()).build())

        env.putAll([BRANCH_NAME: 'main', STAGE_NAME: 'Test stage', BUILD_NUMBER: '7', JOB_NAME: 'seatlock/main',
                    BUILD_URL: 'http://localhost:8090/job/seatlock/job/main/7/'])
        binding.setVariable('env', env)
        binding.setVariable('currentBuild', currentBuild)
        // docker.image(name).inside(args) { body }: just runs the body
        binding.setVariable('docker', [image: { String name -> [inside: { String args, Closure body -> body() }] }])

        helper.registerAllowedMethod('sh', [Map]) { Map m ->
            shell << m.script.toString()
            if (m.returnStdout) {
                return m.script.toString().contains('rev-parse') ? '1a2b3c4\n' : '984\n'
            }
            return m.returnStatus ? 0 : null
        }
        helper.registerAllowedMethod('sh', [String]) { String s -> shell << s; null }
        helper.registerAllowedMethod('configFileProvider', [List, Closure]) { List l, Closure c -> c() }
        helper.registerAllowedMethod('configFile', [Map]) { Map m -> m }
        helper.registerAllowedMethod('readMavenPom', [Map]) { Map m -> [version: '0.1.0-SNAPSHOT'] }
        helper.registerAllowedMethod('slackSend', [Map]) { Map m -> null }
        // Like Jenkins: `error` ends the step with an exception (JenkinsPipelineUnit's default only records the call)
        helper.registerAllowedMethod('error', [String]) { String msg -> throw new Exception(msg) }
    }

    /** Loads vars/<name>.groovy and runs its call(...) */
    Object runStep(String name, Object... args) {
        def step = loadScript("vars/${name}.groovy")
        return step.call(*args)
    }

    List<Map> callsOf(String method) {
        return helper.callStack.findAll { it.methodName == method }.collect { [args: it.args] }
    }
}
