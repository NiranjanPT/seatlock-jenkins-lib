// Tests of the seatlock-lib shared library. Job `seatlock-jenkins-lib`, defined as code in the app repo
// (seatlock/devtools/jenkins/casc/casc.yaml). It does not load the library itself: it only runs `./mvnw test`
// (JenkinsPipelineUnit + JUnit) in a pinned Maven/JDK 21 container, with the shared Maven cache volume.
pipeline {
    agent any
    options {
        timestamps()
        timeout(time: 20, unit: 'MINUTES')
        buildDiscarder(logRotator(numToKeepStr: '10'))
        disableConcurrentBuilds()
    }
    stages {
        stage('Unit tests') {
            steps {
                // The cache volume (also used by the app pipeline), owned by the jenkins uid the container runs as
                sh '''
                    docker volume inspect seatlock-ci-m2 >/dev/null 2>&1 || docker volume create seatlock-ci-m2 >/dev/null
                    docker run --rm --network none -u 0 --entrypoint chown -v seatlock-ci-m2:/v \
                      maven:3.9.16-eclipse-temurin-21 1000:1000 /v
                '''
                script {
                    docker.image('maven:3.9.16-eclipse-temurin-21').inside('-v seatlock-ci-m2:/cache/m2') {
                        withEnv(['HOME=/cache/m2/home', 'MAVEN_USER_HOME=/cache/m2']) {
                            // the image's Maven (no unzip in the image, which the wrapper's checksum check needs)
                            sh 'mkdir -p "$HOME" && mvn -B -ntp -Dmaven.repo.local=/cache/m2/repository test'
                        }
                    }
                }
            }
        }
    }
    post {
        always {
            junit allowEmptyResults: true, testResults: 'target/surefire-reports/TEST-*.xml'
        }
        cleanup {
            cleanWs()
        }
    }
}
