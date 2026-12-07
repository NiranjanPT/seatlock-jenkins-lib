import com.seatlock.ci.ImageTags

/**
 * post/cleanup: removes this build's image tags from the local Docker daemon, by exact name only (never a prune:
 * the daemon is shared with the laptop, and BuildKit's cache keeps the layers for the next build anyway).
 * The pushed copies stay in Nexus (and ECR). Never fails the build.
 */
def call() {
    if (!env.CI_IMAGES) {
        return
    }
    List<String> refs = ImageTags.allRefs(env.CI_IMAGES.split(',') as List, (env.IMAGE_TAGS ?: env.GIT_SHA).split(',') as List)
    // the ECR copies (dockerPush(registry: 'ecr')) are tags of the same images: removed by name as well
    if (env.CI_PUSHED_ECR) {
        refs.addAll(env.CI_PUSHED_ECR.split(',') as List)
    }
    sh label: 'remove local image tags', returnStatus: true, script: "docker image rm ${refs.join(' ')} >/dev/null 2>&1 || true"
}
