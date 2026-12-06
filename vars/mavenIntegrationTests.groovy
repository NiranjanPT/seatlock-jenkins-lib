/**
 * Stage "Backend integration tests": the Testcontainers ITs (Failsafe), after the unit tests and never at the same
 * time (same target/ and jacoco.exec). -DskipUTs: the unit tests already ran in this workspace; the classes are not
 * recompiled. JaCoCo appends, so the report written in `verify` covers unit tests + ITs.
 */
def call() {
    ciStep {
        mavenRun('verify -DskipUTs', [label: 'mvn verify -DskipUTs (ITs + JaCoCo report)', mavenOpts: '-Xmx768m'])
    }
}
