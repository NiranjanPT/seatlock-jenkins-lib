import com.seatlock.ci.ImageTags
import com.seatlock.ci.TrivySummary

/**
 * Stage "Trivy": scans every image built by dockerBuildAll.
 *
 * Policy: the build fails on a CRITICAL vulnerability that has a fixed version (--severity CRITICAL --ignore-unfixed).
 * HIGH and unfixed findings are reported (reports/trivy/<image>.{json,txt}, summary.md), not failing: nothing can be
 * done about an unfixed CVE today, and failing on every HIGH would block every build. A .trivyignore in the
 * repository root is honoured; each entry there must carry a written reason.
 *
 * Isolation: Trivy runs WITHOUT the Docker socket. Each image is exported with `docker save` into a scratch volume and
 * scanned as a tarball (--input), so the scanner never controls the Docker daemon. The vulnerability databases live in
 * a cache volume and are updated once per build.
 */
def call() {
    ciStep {
        def cfg = seatlockConfig()
        String trivy = cfg.images.trivy
        String cache = "-v ${cfg.volumes.trivyCache}:/root/.cache/trivy"
        String scan = "-v ${cfg.volumes.trivyScan}:/scan"
        String offline = '--skip-db-update --skip-java-db-update --scanners vuln --quiet'

        sh 'mkdir -p reports/trivy'
        sh label: 'Trivy DB update', script: """
            docker run --rm ${cache} ${trivy} image --download-db-only --no-progress
            docker run --rm ${cache} ${trivy} image --download-java-db-only --no-progress
        """
        String ignore = ''
        if (fileExists('.trivyignore')) {
            sh label: '.trivyignore', script: "docker run --rm -i ${scan} --entrypoint sh ${trivy} -c 'cat > /scan/.trivyignore' < .trivyignore"
            ignore = '--ignorefile /scan/.trivyignore'
        }

        List<Map> counts = []
        List<String> failed = []
        for (String ref : env.CI_IMAGES.split(',')) {
            String name = ImageTags.shortName(ref)
            sh label: "Trivy report ${name}", script: """
                docker save ${ref} | docker run --rm -i ${scan} --entrypoint sh ${trivy} -c 'cat > /scan/image.tar'
                docker run --rm ${cache} ${scan} ${trivy} image --input /scan/image.tar ${offline} ${ignore} \\
                  --severity HIGH,CRITICAL --format json --output /scan/${name}.json
                docker run --rm ${cache} ${scan} ${trivy} convert --format table --output /scan/${name}.txt /scan/${name}.json
                docker run --rm ${scan} --entrypoint cat ${trivy} /scan/${name}.json > reports/trivy/${name}.json
                docker run --rm ${scan} --entrypoint cat ${trivy} /scan/${name}.txt > reports/trivy/${name}.txt
            """
            int status = sh label: "Trivy gate ${name} (CRITICAL with a fix)", returnStatus: true, script: """
                docker run --rm ${cache} ${scan} ${trivy} image --input /scan/image.tar ${offline} ${ignore} \\
                  --severity CRITICAL --ignore-unfixed --exit-code 1 --format table
            """
            sh label: "Trivy cleanup ${name}", script:
                "docker run --rm ${scan} --entrypoint rm ${trivy} -f /scan/image.tar /scan/${name}.json /scan/${name}.txt"
            Map c = TrivySummary.count(name, readJSON(file: "reports/trivy/${name}.json"))
            counts << c
            if (status != 0) {
                failed << name
            }
        }
        String table = TrivySummary.markdown(counts)
        writeFile file: 'reports/trivy/summary.md', text: table
        env.CI_TRIVY = table
        echo "Trivy summary:\n${table}"
        if (failed) {
            error "Trivy: CRITICAL vulnerabilities with an available fix in ${failed.join(', ')} (reports/trivy/)"
        }
    }
}
