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
    List<String> built = env.CI_IMAGES.split(',') as List
    List<String> tags = (env.IMAGE_TAGS ?: env.GIT_SHA).split(',') as List
    List<String> refs = ImageTags.allRefs(built, tags)
    // The ECR copies (dockerPush(registry: 'ecr')) are tags of the same images, removed by name as well. Their names
    // come from the config, not from env.CI_PUSHED_ECR: that is set only when every push succeeded, so a failed or
    // aborted ECR push (build #19) used to leave its tags behind. A name that was never tagged is harmless:
    // docker image rm reports it and goes on with the others.
    String ecr = seatlockConfig().ecr.registry
    List<String> inEcr = []
    for (String ref : built) {
        inEcr << ImageTags.inRegistry(ImageTags.repository(ref), ecr)
    }
    refs.addAll(ImageTags.allRefs(inEcr, tags))
    sh label: 'remove local image tags', returnStatus: true, script: "docker image rm ${refs.join(' ')} >/dev/null 2>&1 || true"
}
