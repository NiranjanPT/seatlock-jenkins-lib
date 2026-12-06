import com.seatlock.ci.GitopsBump

/**
 * Stage "Deploy dev (gitops)", main only, after "Push images": tells the dev environment to run this build's images by
 * committing their tag to seatlock-gitops; ArgoCD sees the commit and rolls it out. Nothing here talks to a cluster.
 *
 *   1. clone seatlock-gitops (shallow) with the `github-gitops-push` credential: a fine-grained token for that one
 *      repository. git gets it from a GIT_ASKPASS script that reads environment variables, so the token is never
 *      in a URL, the clone's config or the log (Jenkins masks it as well);
 *   2. set `global.image.tag` in charts/seatlock/values-dev.yaml to env.GIT_SHA with yq (pinned image). The key must
 *      already exist: a typo never creates a new key that the chart would ignore;
 *   3. nothing changed (a rebuild of the same commit) = no commit, logged;
 *   4. commit "chore(dev): seatlock <sha>" and push; a push refused because main moved on is retried (fetch, reset,
 *      re-apply) up to 3 times, any other push error fails the stage at once.
 * Sets env.CI_GITOPS (a sentence for Slack and the summary), env.CI_GITOPS_COMMIT and env.CI_GITOPS_URL.
 */
def call() {
    ciStep {
        if (!GitopsBump.shouldRun(env.CI_KIND)) {
            echo "gitops bump: only main deploys to dev (this is a ${env.CI_KIND} build)"
            return
        }
        def cfg = seatlockConfig()
        def g = cfg.gitops
        String tmp = pwd(tmp: true)
        String checkout = "${tmp}/seatlock-gitops"
        String askpass = "${tmp}/gitops-askpass.sh"
        // Prints the user or the token when git asks; the file itself contains no secret
        writeFile file: askpass, text: '#!/bin/sh\ncase "$1" in Username*) echo "$GITOPS_USER" ;; *) echo "$GITOPS_TOKEN" ;; esac\n'
        sh "chmod 700 '${askpass}'"

        withCredentials([usernamePassword(credentialsId: g.credentials,
                                          usernameVariable: 'GITOPS_USER', passwordVariable: 'GITOPS_TOKEN')]) {
            withEnv(["GIT_ASKPASS=${askpass}", 'GIT_TERMINAL_PROMPT=0', "TAG=${env.GIT_SHA}"]) {
                sh "rm -rf '${checkout}' && git clone --quiet --depth 20 --branch ${g.branch} ${g.repo} '${checkout}'"
                dir(checkout) {
                    String result = null
                    for (int attempt = 1; attempt <= g.pushAttempts && result == null; attempt++) {
                        if (attempt > 1) {
                            sh "git fetch --quiet --depth 20 origin ${g.branch} && git reset --quiet --hard origin/${g.branch}"
                        }
                        docker.image(cfg.images.yq).inside('--entrypoint=') {
                            // -e: exit non-zero if the key is missing or null
                            sh "yq -e '${g.tagKey}' ${g.valuesFile} > /dev/null"
                            sh "yq -i '${GitopsBump.yqSet(g.tagKey)}' ${g.valuesFile}"
                        }
                        if (sh(returnStatus: true, script: "git diff --quiet -- ${g.valuesFile}") == 0) {
                            env.CI_GITOPS = "dev already at `${env.GIT_SHA}`: nothing to commit"
                            echo "gitops bump: ${env.CI_GITOPS}"
                            return
                        }
                        writeFile file: "${tmp}/gitops-commit-msg",
                                  text: GitopsBump.commitMessage(g.environment, env.GIT_SHA, env.BUILD_URL)
                        sh "git -c user.name='${g.authorName}' -c user.email='${g.authorEmail}' " +
                           "commit --quiet -F '${tmp}/gitops-commit-msg' -- ${g.valuesFile}"
                        int status = sh(returnStatus: true, label: "git push (attempt ${attempt})",
                                        script: "git push --quiet origin HEAD:${g.branch} > '${tmp}/gitops-push.log' 2>&1")
                        String log = readFile("${tmp}/gitops-push.log")
                        if (status == 0) {
                            result = sh(returnStdout: true, script: 'git rev-parse --short=7 HEAD').trim()
                        } else if (GitopsBump.isRejectedPush(log) && attempt < g.pushAttempts) {
                            echo "gitops bump: push rejected (main moved on), retrying (${attempt}/${g.pushAttempts})"
                        } else {
                            error("gitops bump: git push failed after ${attempt} attempt(s):\n${log}")
                        }
                    }
                    env.CI_GITOPS_COMMIT = result
                    env.CI_GITOPS_URL = GitopsBump.commitUrl(g.repo, result)
                    env.CI_GITOPS = "dev → `${env.GIT_SHA}`: seatlock-gitops <${env.CI_GITOPS_URL}|${result}>"
                    echo "gitops bump: ${g.valuesFile} ${g.tagKey} = ${env.GIT_SHA}, pushed ${result} (${env.CI_GITOPS_URL})"
                }
            }
        }
    }
}
