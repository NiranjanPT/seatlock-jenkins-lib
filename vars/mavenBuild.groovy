/** Stage "Backend unit tests": compile and run the unit tests (Surefire) with the JaCoCo agent (target/jacoco.exec). */
def call() {
    ciStep {
        mavenRun('test', [label: 'mvn test (unit tests + JaCoCo)'])
    }
}
